package dev.voxel.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.shader.spi.PackAdapter;
import dev.voxel.shader.spi.PackAdapter.Boundary;
import dev.voxel.shader.spi.PackAdapter.Compilation;
import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import dev.voxel.vk.DeviceProfile;
import dev.voxel.terrain.MeshCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;

/** One pack adapter and one presentation pipeline per game renderer. */
public final class ShaderLoader<P extends PackAdapter> implements AutoCloseable {
    private final MeshCapture meshes = new MeshCapture();
    private P pack, pending;
    private FramePipeline frames;
    private boolean enabled, rendering;

    public ShaderLoader(P pack) { this.pack = pack; }

    public P active() { return pack; }
    public boolean replacesFog() { return enabled && pack.replacesFog(); }
    public boolean replacesVignette() { return enabled && pack.replacesVignette(); }

    /** Never change the frame contract between beginWorld and presentation. */
    public void replace(P ready) {
        if (pending!=null) pending.close();
        pending=ready;
    }

    public PackAdapter.Exports exports() { return pack.exports(); }
    public void openOptions(Screen parent) { pack.openOptions(parent); }

    private FramePipeline pipeline() {
        if (frames == null) {
            var profile = DeviceProfile.of(RenderSystem.tryGetDevice());
            if (profile != null) frames = new FramePipeline(profile,pack,(FramePresenter)Minecraft.getInstance());
        }
        return frames;
    }

    /** Shader and SDK compilation run independently. Only the loader waits for both. */
    public Compilation prepare() {
        if (!pack.installed() || !VideoSettings.current().on(VideoOption.ENABLED) || pipeline() == null) return null;
        frames.prewarm(Minecraft.getInstance().gameRenderer.mainRenderTarget());
        var shaders = pack.preparePipelines();
        if (!frames.preparing()) return shaders;
        return new Preparation(shaders,frames,System.nanoTime());
    }

    private record Preparation(Compilation shaders, FramePipeline frames, long started) implements Compilation {
        public boolean done() { return (shaders == null || shaders.done()) && !frames.preparing(); }
        public boolean failed() { return shaders != null && shaders.failed(); }
        public double elapsedSeconds() { return (System.nanoTime()-started)*1e-9; }
        public Progress progress() {
            var p = shaders == null ? new Progress(0,0,"") : shaders.progress();
            boolean waiting = frames.preparing();
            return new Progress(p.finished()+(waiting ? 0 : 1),p.total()+1,
                    waiting && p.finished()==p.total() ? "reconstruction" : p.stage());
        }
    }

    public void beginFrame() {
        boolean replaced = pending != null;
        if (replaced) {
            retire();
            pack=pending;
            pending=null;
        }
        rendering = false;
        if (frames != null) frames.startFrame();
        enabled = pack.installed() && VideoSettings.current().on(VideoOption.ENABLED) && DeviceProfile.of(RenderSystem.tryGetDevice()) != null;
        pack.beginFrame(enabled);
        meshes.update(Minecraft.getInstance().level, enabled && pack.terrainMaterials(), enabled ? pack.terrainGeometry() : null, replaced);
    }

    public Matrix4f beginWorld(GameRenderer renderer, Matrix4f projection) {
        rendering = enabled && pack.beginWorld(renderer);
        if (rendering) {
            var camera = renderer.gameRenderState().levelRenderState.cameraRenderState;
            pipeline().begin(renderer.mainRenderTarget(),camera,projection);
        } else if (frames != null) frames.skipWorld();
        return projection;
    }

    public RenderTarget worldTarget(RenderTarget original) {
        return frames == null ? original : frames.target(original);
    }

    public RenderTarget persistentTarget(RenderTarget current) {
        return frames == null ? current : frames.persistentTarget(current);
    }

    public void shade(GameRenderer renderer) {
        if (!rendering) return;
        rendering = false;
        pack.shade(renderer,frames);
    }

    // Some packs finish at the translucent boundary. Late world geometry
    // still belongs in the scene sent to the interpolator.
    public void endWorld(GameRenderer renderer) {
        shade(renderer);
        if (frames == null) return;
        pack.mark(Boundary.BEFORE_INTERPOLATION);
        var client = Minecraft.getInstance();
        // Stateful vanilla post chains cannot safely be evaluated twice.
        frames.generate(frames.interpolating() && !client.isPaused() && client.gui.screen()==null && client.gui.overlay()==null
                && renderer.getAppliedPostEffects().isEmpty());
        pack.mark(Boundary.AFTER_INTERPOLATION);
        frames.publishForeground();
    }

    public GpuTextureView foregroundTarget(GpuTextureView original) {
        return frames == null ? original : frames.foregroundTarget(original);
    }

    public void finishForeground() {
        if (frames != null) frames.finishForeground();
    }

    public java.util.List<? extends RenderTarget> overlayTargets(GpuTextureView destination) {
        return frames == null ? java.util.List.of() : frames.overlayTargets(destination);
    }

    public GpuTextureView present(GpuTextureView original) {
        if (frames == null) return original;
        pack.mark(Boundary.BEFORE_PRESENT);
        var result = frames.compose(original);
        pack.mark(Boundary.AFTER_PRESENT);
        return result;
    }

    public void endFrame() { pack.endFrame(); }

    @Override public void close() {
        if (pending!=null) pending.close();
        pending=null;
        meshes.close();
        retire();
    }

    private void retire() {
        try {
            pack.close();
        } finally {
            if (frames != null) frames.close();
            frames = null;
        }
    }
}
