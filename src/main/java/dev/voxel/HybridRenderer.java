package dev.voxel;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.vk.HybridCompute;
import dev.voxel.vk.DeviceProfile;
import dev.voxel.vk.RayMeshes;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import dev.voxel.terrain.ActorPass;
import dev.voxel.terrain.ActorMotion;
import dev.voxel.terrain.Terrain;
import dev.voxel.world.VoxelWorld;
import dev.voxel.world.HeldLights;
import dev.voxel.world.DistantTerrain;
import dev.voxel.world.DistantWindow;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.data.AtlasIds;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import dev.voxel.vk.PipelineJob;
import dev.voxel.shader.builtin.ShaderSettings;
import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import static dev.voxel.shader.builtin.ShaderOption.*;
import static dev.voxel.KavoraVoxel.LOG;

/** Owns resources for one RenderPearl device. All methods run on the render thread. */
public final class HybridRenderer {
    public static final HybridRenderer INSTANCE = new HybridRenderer();
    // One sample per eighth on both axes. Alternate the two half-pixels
    // and centre the full cycle, including the wrap from frame 7 to 0.
    private static final float[] JITTER_X = {1/16f, -5/16f, 5/16f, -3/16f, 3/16f, -7/16f, 7/16f, -1/16f};
    private static final float[] JITTER_Y = {-3/16f, 5/16f, 1/16f, -5/16f, 7/16f, -1/16f, -7/16f, 3/16f};
    private final ByteBuffer uniforms = ByteBuffer.allocateDirect(336 + 176 + 16 + 32 + 32 + ShaderSettings.UNIFORM_BYTES).order(ByteOrder.nativeOrder());
    private final Matrix4f current = new Matrix4f(), previous = new Matrix4f(), inverse = new Matrix4f();
    public final Terrain terrain = new Terrain();
    public final HeldLights held = new HeldLights();
    private HybridCompute compute;
    private TextureTarget opaque, neutral;
    private ClientLevel level;
    private Skybox skybox;
    private VoxelWorld world;
    private DistantTerrain distant;
    private DistantWindow horizon;
    private boolean archiveWarning;
    private CompletableFuture<Void> archiveDrain = CompletableFuture.completedFuture(null);
    private Vec3 prevEye = Vec3.ZERO;
    private Matrix4f projection;
    private boolean replacedWeather;
    private boolean active, copied, history, disabled;
    private PipelineJob preparing;
    private int frame, width, height;
    private boolean wasImmersed;
    private int steadySky;
    private ShaderSettings frameSettings;
    private int appliedShadow;
    private float sunAngle, rain, prevSun, prevRain, captureOffset;
    private double prevTime;
    private double wetTime = Double.NaN;
    private float moisture;
    private final boolean dryingTest = Boolean.getBoolean("voxel.drying");
    private long previousNanos;
    private int debugView = Integer.getInteger("voxel.view", 0);
    private final float fixedTime = Float.parseFloat(System.getProperty("voxel.fixedTime", "-1"));

    private boolean capturingMeshes;

    private HybridRenderer() {}

    public boolean active() { return active; }
    public VoxelWorld localWorld() { return world; }
    public boolean cloudInferenceAvailable() {
        if (compute != null) return compute.cloudInferenceAvailable();
        var profile = DeviceProfile.of(RenderSystem.tryGetDevice());
        return profile != null && profile.clouds();
    }
    public boolean replacesSediment() { return history && !disabled; }
    public boolean hasKeyLight() { return skybox != Skybox.NONE; }
    public float sunAngle() { return sunAngle; }
    public boolean replacedWeather() { return replacedWeather; }
    public boolean horizonReady() {
        return (world == null || world.bricksReady()) && (horizon == null || distant.caughtUp());
    }
    public boolean capturePhaseReady() { return !history || (frame & 7) == 0; }
    public GpuTextureView lightmap() { return neutral.getColorTextureView(); }

    public GpuTextureView particleLightmap(GpuTextureView bound) {
        // Particle groups snapshot the lightmap during feature preparation.
        if (!active && neutral != null && bound == neutral.getColorTextureView()) {
            return Minecraft.getInstance().gameRenderer.lightmap();
        }
        return bound;
    }

    /** Used only by the opt-in capture client, on the render thread. */
    public void reloadShaders(Path directory, int view) throws IOException {
        if (compute == null) throw new IllegalStateException("No active Vulkan pipeline");
        compute.reload(directory);
        debugView = view;
        history = false;
    }

    /** Exact animation sample for fixed-clock reference sequences. */
    public void setCaptureOffset(float seconds) { captureOffset = seconds; }

    public PipelineJob preparePipelines() {
        if (disabled || compute != null || !VideoSettings.current().on(VideoOption.ENABLED)) return null;
        if (preparing == null) {
            var profile = DeviceProfile.of(RenderSystem.getDevice());
            if (profile == null) return null;
            preparing = new PipelineJob(profile, DistantWindow.ENABLED && DistantTerrain.SURFACES);
        }
        return preparing;
    }

    public void beginFrame() {
        var client = Minecraft.getInstance();
        boolean levelChanged = level != client.level;
        if (levelChanged) {
            closeDistant();
            held.begin(null);
            if (level != null) ((VoxelWorld.Tracked)level).voxel$watch(null);
            world = null;
            level = client.level;
            wetTime = Double.NaN;
            moisture = 0;
            skybox = level == null ? null : level.dimensionType().skybox();
            history = false;
        }
        if (disabled) return;
        // Changing the applied mode requests the meshes already resident
        // in Sodium once. No retained CPU mirror in the soft-shadow mode.
        boolean capture = skybox == Skybox.OVERWORLD && DeviceProfile.raysAvailable()
                && VideoSettings.current().on(VideoOption.ENABLED) && ShaderSettings.saved().on(SHADOW_MODE);
        if (levelChanged || capture != capturingMeshes) {
            capturingMeshes = capture;
            history = false;
            RayMeshes.capture(capture);
            if (capture && !levelChanged) {
                var renderer = SodiumWorldRenderer.instanceNullable();
                if (renderer != null) renderer.reload();
            }
        }
        ShaderSettings next = ShaderSettings.live();
        int shadow = ShaderSettings.saved().get(SHADOW_TEXELS);
        if (next != frameSettings || appliedShadow != shadow) {
            if (appliedShadow != shadow || next.invalidatesHistory(frameSettings)) history = false;
            appliedShadow = shadow;
            frameSettings = next;
        }
        if (compute == null && level != null && VideoSettings.current().on(VideoOption.ENABLED)) {
            var device = RenderSystem.getDevice();
            if (DeviceProfile.of(device) == null) {
                LOG.warn("Hybrid lighting needs Vulkan. Keeping the current renderer.");
                disabled = true;
                return;
            }
            // Alternate entry paths and toggling the renderer in a world
            // must not turn pipeline creation into a blocking first frame.
            var job = preparePipelines();
            if (job == null || !job.done()) return;
            if (job.failed()) { disabled = true; return; }
            try {
                compute = new HybridCompute(VoxelWorld.BYTES, DistantWindow.ENABLED, job);
                preparing = null;
                neutral = new TextureTarget("Neutral lightmap", 16, 16, GpuFormat.RGBA8_UNORM, null);
                device.createCommandEncoder().clearColorTexture(neutral.getColorTexture(), new Vector4f(1));
                LOG.info("Hybrid Vulkan lighting initialized on {}", device.getDeviceInfo().name());
            } catch (IOException | RuntimeException e) {
                LOG.error("Could not initialize hybrid lighting, keeping base rendering", e);
                close();
                disabled = true;
                return;
            }
        }
        if (compute != null) compute.beginFrame();
    }

    public void endFrame() {
        if (compute != null) compute.endFrame();
    }

    public RenderTarget worldTarget(RenderTarget target) {
        return compute == null ? target : compute.frames.target(target);
    }

    public RenderTarget overlayTarget() {
        return compute == null ? null : compute.frames.overlayTarget();
    }

    public void generate() {
        if (compute != null) compute.generate();
    }

    public com.mojang.renderpearl.api.textures.GpuTextureView present(com.mojang.renderpearl.api.textures.GpuTextureView color) {
        return compute == null ? color : compute.present(color);
    }

    public Matrix4f prepare(GameRenderer renderer, Matrix4f matrix) {
        var state = renderer.gameRenderState().levelRenderState;
        var camera = state.cameraRenderState;
        var target = renderer.mainRenderTarget();
        active = compute != null && level != null && VideoSettings.current().on(VideoOption.ENABLED) && !renderer.useImprovedTransparency()
                && (camera.fogType == FogType.NONE || camera.fogType == FogType.WATER) && !camera.isPanoramicMode
                && !state.renderWireframeTerrain && target.hasDepth()
                && (skybox == Skybox.OVERWORLD || (skybox == Skybox.NONE && level.dimension() == Level.NETHER)
                        || (skybox == Skybox.END && level.dimension() == Level.END));
        copied = replacedWeather = false;
        terrain.reset();
        held.begin(active ? level : null);
        ActorPass.INSTANCE.begin();
        ActorMotion.INSTANCE.begin(active ? level : null, camera.pos);
        if (!active) {
            history = false;
            return matrix;
        }
        // Sodium suppresses the sky pass underwater. When the player
        // joins submerged, no SkyRenderer may have been created yet.
        var sky = state.skyRenderState;
        if (skybox != Skybox.OVERWORLD) {
            // The End's luminous disc stays on the same XY meridian as
            // the shadow sweep. The Nether has no celestial light.
            sunAngle = skybox == Skybox.END ? -1.254f : 0;
            rain = 0;
        } else if (sky.skybox == Skybox.OVERWORLD) {
            sunAngle = sky.sunAngle;
            rain = 1 - sky.rainBrightness;
        } else {
            float partial = state.worldPartialTicks;
            float degrees = renderer.mainCamera().attributeProbe().getValue(EnvironmentAttributes.SUN_ANGLE, partial);
            sunAngle = degrees * ((float)Math.PI / 180);
            rain = level.getRainLevel(partial);
        }
        state.cloudColor = 0;
        int sample = frame & 7;
        projection = matrix;
        if (compute.frames.begin(target)) history = false;
        boolean taa = VideoSettings.current().on(VideoOption.TAA);
        return compute.frames.jitter(matrix,frame,taa ? JITTER_X[sample] : 0,taa ? JITTER_Y[sample] : 0);
    }

    public void copyOpaque(RenderTarget target) {
        if (opaque == null) {
            opaque = new TextureTarget("Opaque world", target.width, target.height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        } else if (target.width != opaque.width || target.height != opaque.height) {
            opaque.resize(target.width, target.height);
        }
        opaque.copyDepthFrom(target);
        opaque.copyColorFrom(target);
        copied = true;
    }

    private double sunTravel(float angle) {
        return Math.abs(Math.IEEEremainder(angle - prevSun, 2 * Math.PI));
    }

    // The environment table is world-aligned and excludes the bright discs.
    // Below the deck, a one-metre translation shifts its nearest feature by
    // much less than one angular texel. Refresh one row out of four only
    // while that bound, the illumination and the advection rate are stable.
    private int skyStride(boolean continuous, Vec3 eye, float sun, float rain, float advance) {
        double distance = eye.distanceToSqr(prevEye);
        boolean same = continuous && distance == 0 && advance == 0 && sun == prevSun && rain == prevRain;
        steadySky = same ? Math.min(steadySky + 1, 5) : 0;
        if (frameSettings.on(FULL_SKY) || !continuous) return 1;
        if (steadySky >= 4) return 0;
        double budget = Math.max(0, 960 - eye.y) * .001;
        if (advance < 0 || advance > .05f || sunTravel(sun) > .0003 ||
                Math.abs(prevRain - rain) > .002f || Math.sqrt(distance) + 9*advance > budget) return 1;
        return 4;
    }

    public void shade(GameRenderer renderer) {
        if (!active) return;
        active = false;
        var target = renderer.mainRenderTarget();
        var state = renderer.gameRenderState().levelRenderState;
        var camera = state.cameraRenderState;
        var eye = camera.pos;
        var block = camera.blockPos;
        compute.beginWorldUpdate();
        if (world == null || !world.currentModels()) {
            boolean islands = level.dimension() == Level.END && skybox == Skybox.END
                    && level.getMinY() == 0 && level.getHeight() == 256;
            if (!islands && (level.dimension() != Level.OVERWORLD || skybox != Skybox.OVERWORLD)) {
                // The device outlives a level. Retire the previous ring and
                // emitter bits before any reflection reads the shared buffer.
                if (DistantWindow.ENABLED) DistantWindow.invalidate(compute::uploadDistant);
            } else if (distant == null && DistantWindow.ENABLED) {
                distant = new DistantTerrain(level, islands, compute::uploadSurface,compute.surfaceBytes());
                horizon = new DistantWindow(distant, compute::uploadDistant, compute.distantBytes());
                archiveWarning = false;
            }
            world = new VoxelWorld(distant);
            history = false;
        }
        // Surface water evaporates over game time. Rain streaks, sky
        // and splashes keep tracking the current precipitation instead.
        double nowSeconds = (state.gameTime + (double)state.worldPartialTicks) * .05;
        if (Double.isNaN(wetTime) || nowSeconds < wetTime || (fixedTime>=0 && !dryingTest)) moisture = rain;
        else moisture = Math.max(rain, moisture - (float)(nowSeconds-wetTime)/40f);
        wetTime = nowSeconds;
        world.update(level, block.getX(), block.getY(), block.getZ(), moisture > 0, compute::upload);

        current.set(projection).mul(camera.viewRotationMatrix);
        // Use the game's effective geometry radius, independent of fog mods.
        int terrainRadius = SectionPos.sectionToBlockCoord(renderer.gameRenderState().optionsRenderState.renderDistance);
        int surfaceInstances = 0;
        compute.beginDistantUpdate();
        if (horizon != null) {
            horizon.update(world, block.getX(), block.getY(), block.getZ(), target.height, current);
            var surfaces = distant.surfaces();
            if (surfaces != null) {
                surfaces.update(block.getX(),block.getY(),block.getZ(),target.height,terrainRadius,current);
                surfaceInstances = surfaces.instances();
            }
            if (!archiveWarning && distant.failure() != null) {
                LOG.warn("Distant terrain using live observations only", distant.failure());
                archiveWarning = true;
            }
        }

        var mobile = world.collectLights(held, renderer);
        world.uploadPalette(compute::upload);
        compute.endWorldUpdate(distant == null ? 0 : distant.pendingChunks());

        current.invert(inverse);
        float a = sunAngle;
        boolean continuous = history && width == target.width && height == target.height
                && eye.distanceToSqr(prevEye) < 16
                && sunTravel(a) < .04 && Math.abs(prevRain - rain) < .25f;
        boolean immersed = camera.fogType == FogType.WATER;
        boolean valid = continuous && immersed == wasImmersed;
        wasImmersed = immersed;
        width = target.width;
        height = target.height;
        uniforms.clear();
        inverse.get(0, uniforms);
        current.get(64, uniforms);
        previous.get(128, uniforms);
        uniforms.position(192);
        // Local floating-point coordinates are relative to the integer clipmap origin.
        uniforms.putFloat((float)(eye.x-world.minX())).putFloat((float)(eye.y-world.minY()))
                .putFloat((float)(eye.z-world.minZ())).putFloat(!valid ? 0 : world.edited() ? -1 : 1);
        uniforms.putInt(world.minX()).putInt(world.minY()).putInt(world.minZ()).putInt(frame++);
        var light = Daylight.at(a);
        uniforms.putFloat(light.x()).putFloat(light.y()).putFloat(Daylight.RADIUS).putFloat(rain);
        uniforms.putFloat(light.lightX()).putFloat(light.lightY()).putFloat(light.moon() ? 1 : 0).putFloat(light.weight());
        uniforms.putFloat((float)(eye.x-prevEye.x)).putFloat((float)(eye.y-prevEye.y))
                .putFloat((float)(eye.z-prevEye.z)).putFloat(terrainRadius);
        double seconds = fixedTime >= 0 ? (double)fixedTime + captureOffset
                : (state.gameTime + (double)state.worldPartialTicks) * .05;
        uniforms.putFloat((float)(eye.x % 65536)).putFloat((float)eye.y).putFloat((float)(eye.z % 65536))
                .putFloat((float)(seconds % 65536));
        float advance = (float)(seconds - prevTime);
        // The full-sphere End map has no camera translation. Rebuild both
        // reflected radiance and its integral on the same simulation beat.
        boolean endUpdate = !continuous || Math.floor(seconds*16) != Math.floor(prevTime*16);
        int skyStride = skybox == Skybox.OVERWORLD ? skyStride(continuous, eye, a, rain, advance)
                : skybox == Skybox.END && endUpdate ? 1 : 0;
        var precip = state.weatherRenderState;
        // A mod may extend vanilla's 3..10 block range. In that case let
        // the original renderer draw its complete weather instead.
        boolean replace = terrain.captured() && precip.radius <= 10;
        int radius = replace && (!precip.rainColumns.isEmpty() || !precip.snowColumns.isEmpty()) ? precip.radius : 0;
        int splashes = switch (Minecraft.getInstance().options.particles().get()) {
            case MINIMAL -> 0;
            case DECREASED -> 1;
            default -> 2;
        };
        if (!frameSettings.on(PARTICLES)) { radius = 0; splashes = 0; }
        int flags = (terrain.captured() ? 1 : 0) | (skyStride << 1) | (radius << 4) | (splashes << 8)
                | (immersed ? 1 << 10 : 0) | (skybox == Skybox.NONE ? 1 << 11 : 0) | (skybox == Skybox.END ? 1 << 12 : 0)
                | (surfaceInstances>0 ? 1 << 13 : 0) | (terrain.labIndex()!=null ? 1 << 14 : 0);
        if (compute.frames.reconstructing()) flags |= 1 << 16;
        if (mobile.hasRemaining()) flags |= 1 << 15;
        uniforms.putInt(width).putInt(height).putInt(flags).putInt(debugView);
        long now = System.nanoTime();
        float elapsed = Math.clamp((now-previousNanos)*1e-9f, 0f, .25f);
        previousNanos = now;
        // A paused simulation can still render. Water advection uses game time,
        // whereas the exposure controller responds to wall-clock time.
        uniforms.putFloat(elapsed).putFloat(continuous ? 1 : 0)
                .putFloat(valid && advance > 0 && advance < .125f ? advance : 0).putFloat(ActorPass.INSTANCE.sun.phaseCode());
        prevTime = seconds;
        compute.frames.camera(uniforms,camera,projection,elapsed,valid);
        int mask = uniforms.position();
        for (int i = 0; i < 22; i++) uniforms.putLong(0);
        if (radius > 0) {
            for (ColumnInstance c : precip.rainColumns) markWeather(block, c, mask);
            for (ColumnInstance c : precip.snowColumns) markWeather(block, c, mask+4);
        }
        // Twenty-one pairs leave the last two words free. Keep the FFT
        // clock precise and advect precipitation on an integer lattice.
        uniforms.putInt(mask+168, (int)((long)(seconds / 256) & 1023));
        uniforms.putFloat(mask+172, (float)(seconds % 256));
        // Keep random flashes out of deterministic frame comparisons.
        var flash = skybox == Skybox.END && fixedTime < 0 ? level.endFlashState() : null;
        if (flash != null) {
            // SkyRenderer draws its flash along Ry(180-y) Rx(-90-x) +Y.
            double y = Math.toRadians(180 - flash.getYAngle());
            double x = Math.toRadians(-90 - flash.getXAngle());
            uniforms.putFloat((float)(Math.sin(y)*Math.sin(x))).putFloat((float)Math.cos(x))
                    .putFloat((float)(Math.cos(y)*Math.sin(x))).putFloat(flash.getIntensity(state.worldPartialTicks));
        } else {
            // In the Overworld this slot holds the film reservoir and the
            // inverse rotation of the celestial sphere since the last frame.
            float turn = continuous && skybox == Skybox.OVERWORLD ? prevSun - a : 0;
            uniforms.putFloat(skybox == Skybox.OVERWORLD ? moisture : 0)
                    .putFloat((float)Math.sin(turn)).putFloat((float)Math.cos(turn)).putFloat(0);
        }
        // Reduce the independent cloud periods in doubles. The terrain's
        // 65536 m wrap and the simulation clock are not periods of the maps.
        double x = eye.x - 9.39692620786 * seconds, z = eye.z - 3.42020143326 * seconds;
        uniforms.putFloat((float)Math.IEEEremainder(x, 2560000))
                .putFloat((float)Math.IEEEremainder(5 * seconds, 2000))
                .putFloat((float)Math.IEEEremainder(z, 2560000)).putFloat(0);
        double dx = 10.2606042998 * seconds, dz = 28.1907786236 * seconds;
        double u = (eye.x-1.5*dx)/20000, v = (eye.z-1.5*dz)/20000;
        uniforms.putFloat((float)Math.IEEEremainder(eye.x-dx, 3144000))
                .putFloat((float)Math.IEEEremainder(eye.z-dz, 3144000))
                .putFloat((float)Math.IEEEremainder(-.737368878*u-.675490294*v, 1))
                .putFloat((float)Math.IEEEremainder(.675490294*u-.737368878*v, 1));
        world.writeEditMask(uniforms);
        frameSettings.write(uniforms,compute.frames.reconstructing() || VideoSettings.current().on(VideoOption.TAA));
        uniforms.flip();
        // Rain and suspended sediment share a screen-space particle buffer.
        int particleRadius = immersed && splashes > 0 ? Math.max(8, radius) : radius;
        history = compute.render(target, uniforms, mobile, copied ? opaque.getDepthTextureView() : null,
                copied ? opaque.getColorTextureView() : null, terrain,
                Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).getTextureView(),
                ActorPass.INSTANCE.sun.depth(), skybox, world.bricksChanged(), skyStride,
                (float)Math.atan2(light.lightX(), light.lightY()), light.y(), particleRadius, surfaceInstances);
        if (history) ActorPass.INSTANCE.hands.prepare(held.viewLighting());
        if (history && immersed) state.playerRenderState.waterOverlay = null;
        replacedWeather = history && replace;
        if (!history) world = null;
        previous.set(current);
        prevEye = eye;
        prevSun = a;
        prevRain = rain;
    }

    // The game has already classified these columns at the camera's
    // altitude, which can differ from the biome on the surface below.
    private void markWeather(BlockPos eye, ColumnInstance column, int start) {
        int row = start + 8*(column.z() - eye.getZ() + 10);
        int bit = 1 << (column.x() - eye.getX() + 10);
        uniforms.putInt(row, uniforms.getInt(row) | bit);
    }

    private void closeDistant() {
        if (distant != null) {
            if (Boolean.getBoolean("voxel.profile")) {
                LOG.info("Distant terrain captured {} restored {} pages {} pending {} dropped {} rejected {}",
                    distant.captured(), distant.restored(), horizon.uploadedPages(), distant.pendingChunks(),
                    distant.droppedChunks(), distant.rejectedRecords());
            }
            distant.close();
            // A disconnect may precede device shutdown by several frames.
            // Track the drain across level changes without stalling rendering.
            var done = distant.closed().exceptionally(error -> {
                LOG.warn("Could not finish distant terrain archive", error);
                return null;
            });
            archiveDrain = archiveDrain.isDone() ? done : CompletableFuture.allOf(archiveDrain, done);
            distant = null;
            horizon = null;
        }
    }

    public void close() {
        if (preparing != null) preparing.close();
        preparing = null;
        closeDistant();
        if (compute != null) compute.close();
        ActorMotion.INSTANCE.begin(null, Vec3.ZERO);
        held.begin(null);
        ActorPass.INSTANCE.reset();
        terrain.close();
        if (opaque != null) opaque.destroyBuffers();
        if (neutral != null) neutral.destroyBuffers();
        compute = null;
        opaque = neutral = null;
        replacedWeather = active = history = false;
        world = null;
        if (level != null) ((VoxelWorld.Tracked)level).voxel$watch(null);
        level = null;
        if (!archiveDrain.isDone()) {
            try {
                archiveDrain.get(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                LOG.warn("Distant terrain archive did not finish before shutdown", e);
            }
        }
    }
}
