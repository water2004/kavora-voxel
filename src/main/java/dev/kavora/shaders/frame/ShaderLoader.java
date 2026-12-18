package dev.kavora.shaders.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.kavora.shaders.shader.spi.HostSpec;
import dev.kavora.shaders.shader.spi.HostSpec.Effect;
import dev.kavora.shaders.shader.spi.PackAdapter;
import dev.kavora.shaders.shader.spi.PackAdapter.Boundary;
import dev.kavora.shaders.shader.spi.PackAdapter.Compilation;
import dev.kavora.shaders.settings.VideoOption;
import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.vk.DeviceProfile;
import dev.kavora.shaders.terrain.MeshCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;

/** One pack adapter and one presentation pipeline per game renderer. */
public final class ShaderLoader<P extends PackAdapter> implements AutoCloseable {
    private final MeshCapture meshes = new MeshCapture();
    private P pack, pending;
    private FramePipeline frames;
    private enum State { IDLE, EXTRACTING, RENDERING, COMPOSED }
    private State state = State.IDLE;
    private HostSpec contract = HostSpec.VANILLA;
    private Level tickLevel;

    public ShaderLoader(P pack) { this.pack = pack; }

    public P active() { return pack; }

    private boolean eligible(GameRenderer renderer) {
        return switch (state) {
            case IDLE -> false;
            case EXTRACTING -> renderer.gameRenderState().shouldRenderLevel && pack.canRender(renderer);
            case RENDERING, COMPOSED -> true;
        };
    }

    public HostSpec.Terrain terrainVisibility() {
        return eligible(Minecraft.getInstance().gameRenderer) ? contract.terrain() : HostSpec.Terrain.VANILLA;
    }

    /** Extraction precedes drawing. Draw hooks wait for an actual output. Ticks may run between frames. */
    public boolean owns(Effect effect) {
        return owns(effect,Minecraft.getInstance().level);
    }

    public boolean owns(Effect effect, Level level) {
        if (!contract.owns().contains(effect)) return false;
        return switch (effect.phase) {
            case EXTRACTION -> eligible(Minecraft.getInstance().gameRenderer);
            case WORLD, OVERLAY, COMPOSITION -> state==State.COMPOSED;
            case TICK -> level!=null && level==tickLevel && level==Minecraft.getInstance().level;
        };
    }

    public boolean needsWorldPass() { return state==State.RENDERING && contract.needsWorldPass(); }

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
        if (frames != null) frames.startFrame();
        boolean enabled = pack.installed() && VideoSettings.current().on(VideoOption.ENABLED) && DeviceProfile.of(RenderSystem.tryGetDevice()) != null;
        pack.beginFrame(enabled);
        contract = enabled ? pack.host() : HostSpec.VANILLA;
        state = enabled ? State.EXTRACTING : State.IDLE;
        if (!enabled || tickLevel!=Minecraft.getInstance().level) tickLevel=null;
        meshes.update(Minecraft.getInstance().level, enabled ? pack.terrainFields() : java.util.Set.of(),
                enabled ? pack.terrainGeometry() : null, replaced);
    }

    public Matrix4f beginWorld(GameRenderer renderer, Matrix4f projection) {
        if (eligible(renderer)) {
            state = State.RENDERING;
            var camera = renderer.gameRenderState().levelRenderState.cameraRenderState;
            pipeline().begin(renderer.mainRenderTarget(),camera,projection);
            pack.beginWorld(renderer,frames);
        } else {
            if (state!=State.IDLE) pack.skipWorld();
            state = State.IDLE;
            if (frames != null) frames.skipWorld();
        }
        return projection;
    }

    public RenderTarget worldTarget(RenderTarget original) {
        return frames == null ? original : frames.target(original);
    }

    public RenderTarget persistentTarget(RenderTarget current) {
        return frames == null ? current : frames.persistentTarget(current);
    }

    public void shade(GameRenderer renderer,Runnable translucent) {
        if (state!=State.RENDERING) {
            if (translucent!=null) translucent.run();
            return;
        }
        state = pack.shade(renderer,frames,translucent) ? State.COMPOSED : State.IDLE;
    }

    // Some packs finish at the translucent boundary. Late world geometry
    // still belongs in the scene sent to the interpolator.
    public void endWorld(GameRenderer renderer) {
        shade(renderer,null);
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

    public void endFrame() {
        tickLevel = state==State.COMPOSED ? Minecraft.getInstance().level : null;
        state = State.IDLE;
        pack.endFrame();
    }

    @Override public void close() {
        if (pending!=null) pending.close();
        pending=null;
        meshes.close();
        retire();
    }

    private void retire() {
        state = State.IDLE;
        contract = HostSpec.VANILLA;
        tickLevel = null;
        try {
            pack.close();
        } finally {
            if (frames != null) frames.close();
            frames = null;
        }
    }
}
