package dev.voxel.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.frame.HostSpec.Effect;
import dev.voxel.frame.WorldRenderer.Boundary;
import dev.voxel.frame.WorldRenderer.Compilation;
import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import dev.voxel.vk.DeviceProfile;
import dev.voxel.terrain.MeshCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;

/** Coordinates scene extraction, shading and presentation on the game render thread. */
public final class RenderCoordinator implements AutoCloseable {
    private final MeshCapture meshes = new MeshCapture();
    private final WorldRenderer world;
    private FramePipeline frames;
    private enum State { IDLE, EXTRACTING, RENDERING, COMPOSED }
    private State state = State.IDLE;
    private HostSpec contract = HostSpec.VANILLA;
    private Level tickLevel;

    public RenderCoordinator(WorldRenderer world) { this.world = world; }

    private boolean eligible(GameRenderer renderer) {
        return switch (state) {
            case IDLE -> false;
            case EXTRACTING -> renderer.gameRenderState().shouldRenderLevel && world.canRender(renderer);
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


    private FramePipeline pipeline() {
        if (frames == null) {
            var profile = DeviceProfile.of(RenderSystem.tryGetDevice());
            if (profile != null) frames = new FramePipeline(profile,world,(FramePresenter)Minecraft.getInstance());
        }
        return frames;
    }

    /** Shader and SDK compilation run independently. Only the preparation screen waits for both. */
    public Compilation prepare() {
        if (!VideoSettings.current().on(VideoOption.ENABLED) || pipeline() == null) return null;
        frames.prewarm(Minecraft.getInstance().gameRenderer.mainRenderTarget());
        var shaders = world.preparePipelines();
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
        boolean enabled = VideoSettings.current().on(VideoOption.ENABLED) && DeviceProfile.of(RenderSystem.tryGetDevice()) != null;
        if (frames != null) frames.startFrame(enabled,Minecraft.getInstance().level != null);
        world.beginFrame(enabled);
        contract = enabled ? world.host() : HostSpec.VANILLA;
        state = enabled ? State.EXTRACTING : State.IDLE;
        if (!enabled || tickLevel!=Minecraft.getInstance().level) tickLevel=null;
        meshes.update(Minecraft.getInstance().level, enabled ? world.terrainFields() : java.util.Set.of(),
                enabled ? world.terrainGeometry() : null);
    }

    public Matrix4f beginWorld(GameRenderer renderer, Matrix4f projection) {
        if (eligible(renderer)) {
            state = State.RENDERING;
            var camera = renderer.gameRenderState().levelRenderState.cameraRenderState;
            pipeline().begin(renderer.mainRenderTarget(),camera,projection);
            world.beginWorld(renderer,frames);
        } else {
            if (state!=State.IDLE) world.skipWorld();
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
        state = world.shade(renderer,frames,translucent) ? State.COMPOSED : State.IDLE;
    }

    // Shading ends at the translucent boundary. Late world geometry
    // still belongs in the scene sent to the interpolator.
    public void endWorld(GameRenderer renderer) {
        shade(renderer,null);
        if (frames == null) return;
        world.mark(Boundary.BEFORE_INTERPOLATION);
        var client = Minecraft.getInstance();
        // Stateful vanilla post chains cannot safely be evaluated twice.
        frames.generate(frames.interpolating() && !client.isPaused() && client.gui.screen()==null && client.gui.overlay()==null
                && renderer.getAppliedPostEffects().isEmpty());
        world.mark(Boundary.AFTER_INTERPOLATION);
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
        world.mark(Boundary.BEFORE_PRESENT);
        var result = frames.compose(original);
        world.mark(Boundary.AFTER_PRESENT);
        return result;
    }

    public void endFrame() {
        tickLevel = state==State.COMPOSED ? Minecraft.getInstance().level : null;
        state = State.IDLE;
        world.endFrame();
    }

    @Override public void close() {
        meshes.close();
        state = State.IDLE;
        contract = HostSpec.VANILLA;
        tickLevel = null;
        try {
            world.close();
        } finally {
            if (frames != null) frames.close();
            frames = null;
        }
    }
}
