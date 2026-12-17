package dev.voxel.terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.world.HeldLights;
import dev.voxel.world.VoxelWorld;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

/**
 * Optional material capture shared by the Minecraft hooks. Until a pack asks
 * for capture, terrain, vanilla lighting and weather keep their normal paths.
 */
public final class SceneCapture implements AutoCloseable {
    public static final SceneCapture INSTANCE = new SceneCapture();
    public final Terrain terrain = new Terrain();
    public final HeldLights held = new HeldLights();
    private TextureTarget opaque, neutral;
    private VoxelWorld world;
    private boolean active, copied, keyLight, weather, sediment;
    private float sunAngle;

    private SceneCapture() {}

    public VoxelWorld localWorld() { return world; }
    public void observe(VoxelWorld world) { this.world = world; }
    public boolean active() { return active; }
    public boolean replacedWeather() { return weather; }
    public boolean replacesSediment() { return sediment; }

    public void begin(ClientLevel level, Vec3 eye, boolean keyLight, float sunAngle) {
        active = level != null;
        this.keyLight = keyLight;
        this.sunAngle = sunAngle;
        copied = weather = false;
        if (active) ensureLightmap();
        else sediment = false;
        terrain.reset();
        held.begin(level);
        ActorPass.INSTANCE.begin();
        ActorMotion.INSTANCE.begin(level,eye);
    }

    /** Resume vanilla lighting for late particles and overlays. */
    public void end() { active = false; }

    public void replaceParticles(boolean weather, boolean sediment) {
        this.weather = weather;
        this.sediment = sediment;
    }

    public GpuTextureView lightmap() { return neutral.getColorTextureView(); }

    private void ensureLightmap() {
        if (neutral == null) {
            neutral = new TextureTarget("Neutral lightmap",16,16,GpuFormat.RGBA8_UNORM,null);
            RenderSystem.getDevice().createCommandEncoder().clearColorTexture(neutral.getColorTexture(),new Vector4f(1));
        }
    }

    public GpuTextureView particleLightmap(GpuTextureView bound) {
        // Particle groups snapshot the lightmap during feature preparation.
        return !active && neutral != null && bound == neutral.getColorTextureView()
                ? Minecraft.getInstance().gameRenderer.lightmap() : bound;
    }

    /** Both the actor depth test and the scene copy require the solid pass to be closed. */
    public void finishOpaque(GameRenderer renderer) {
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
        if (opaque == null) {
            opaque = new TextureTarget("Opaque world",target.width,target.height,GpuFormat.RGBA8_UNORM,GpuFormat.D32_FLOAT);
        } else if (target.width != opaque.width || target.height != opaque.height) {
            opaque.resize(target.width,target.height);
        }
        opaque.copyDepthFrom(target);
        opaque.copyColorFrom(target);
        copied = true;
    }

    public GpuTextureView opaqueDepth() { return copied ? opaque.getDepthTextureView() : null; }
    public GpuTextureView opaqueColor() { return copied ? opaque.getColorTextureView() : null; }

    @Override public void close() {
        ActorMotion.INSTANCE.begin(null,Vec3.ZERO);
        held.begin(null);
        ActorPass.INSTANCE.reset();
        terrain.close();
        if (opaque != null) opaque.destroyBuffers();
        if (neutral != null) neutral.destroyBuffers();
        opaque = neutral = null;
        world = null;
        weather = sediment = active = copied = false;
    }
}
