package dev.voxel.terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.world.HeldLights;
import dev.voxel.world.VoxelWorld;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Optional material capture shared by the Minecraft hooks. Until a pack asks
 * for capture, terrain, vanilla lighting and weather keep their normal paths.
 */
public final class SceneCapture implements AutoCloseable {
    public static final SceneCapture INSTANCE = new SceneCapture();
    public final Terrain terrain = new Terrain();
    public final HeldLights held = new HeldLights();
    /** Borrowed views of this frame only. Forward is premultiplied over transparent
     * black, with reversed depth initially copied from the opaque scene. */
    public record Layers(GpuTextureView opaqueDepth, GpuTextureView opaqueColor,
                         GpuTextureView forwardDepth, GpuTextureView forwardColor,
                         GpuTextureView actorDepth, GpuTextureView labIndex, SceneTargets attachments,
                         GpuTextureView handColor,GpuTextureView handDepth) {}

    private TextureTarget opaque, forward;
    private boolean separateForward;
    private VoxelWorld world;
    private boolean active, copied, keyLight, weather, splashes, sediment;
    private float sunAngle;

    private SceneCapture() {}

    public VoxelWorld localWorld() { return world; }
    public void observe(VoxelWorld world) { this.world = world; }
    public boolean active() { return active; }
    public boolean replacedWeather() { return weather; }
    public boolean replacesSplashes() { return splashes; }
    public boolean replacesSediment() { return sediment; }

    public void begin(ClientLevel level, Vec3 eye, boolean keyLight, float sunAngle, boolean separateForward) {
        active = level != null;
        this.separateForward = separateForward;
        this.keyLight = keyLight;
        this.sunAngle = sunAngle;
        copied = weather = false;
        if (!active) splashes = sediment = false;
        terrain.reset();
        if (SceneShaders.targets!=null) SceneShaders.targets.reset();
        held.begin(level);
        ActorPass.INSTANCE.begin();
        ActorMotion.INSTANCE.begin(level,eye);
    }

    public void end() { active = false; }

    public void replaceEffects(boolean weather, boolean splashes, boolean sediment) {
        this.weather = weather;
        this.splashes = splashes;
        this.sediment = sediment;
    }

    /** Both the actor depth test and the scene copy require the solid pass to be closed. */
    public RenderTarget finishOpaque(GameRenderer renderer) {
        var target = renderer.mainRenderTarget();
        try {
            if (keyLight) {
                var camera = renderer.gameRenderState().levelRenderState.cameraRenderState;
                ActorPass.INSTANCE.sun.render(camera.pos, sunAngle);
            }
            terrain.recordActors(target.getDepthTextureView());
        } finally {
            ActorMotion.INSTANCE.end();
        }
        opaque = snapshot("Opaque world", opaque, target);
        opaque.copyColorFrom(target);
        copied = true;
        if (!separateForward) return target;
        forward = snapshot("Forward features", forward, target);
        return forward;
    }

    private static TextureTarget snapshot(String name, TextureTarget layer, RenderTarget target) {
        if (layer == null) {
            layer = new TextureTarget(name, target.width, target.height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        } else if (target.width != layer.width || target.height != layer.height) {
            layer.resize(target.width, target.height);
        }
        layer.copyDepthFrom(target);
        return layer;
    }

    public Layers layers() {
        boolean split = copied && separateForward;
        var hands=ActorPass.INSTANCE.hands.layer();
        return new Layers(copied ? opaque.getDepthTextureView() : null, copied ? opaque.getColorTextureView() : null,
                split ? forward.getDepthTextureView() : null, split ? forward.getColorTextureView() : null,
                copied ? ActorPass.INSTANCE.sun.depth() : null, terrain.labIndex(),
                terrain.captured() || hands!=null ? SceneShaders.targets : null,
                hands==null ? null : hands.getColorTextureView(), hands==null ? null : hands.getDepthTextureView());
    }

    @Override public void close() {
        ActorMotion.INSTANCE.begin(null,Vec3.ZERO);
        held.begin(null);
        ActorPass.INSTANCE.reset();
        terrain.close();
        if (opaque != null) opaque.destroyBuffers();
        if (forward != null) forward.destroyBuffers();
        opaque = forward = null;
        world = null;
        weather = splashes = sediment = active = copied = false;
    }
}
