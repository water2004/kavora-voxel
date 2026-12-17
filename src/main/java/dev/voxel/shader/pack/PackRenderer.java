package dev.voxel.shader.pack;

import dev.voxel.Daylight;
import dev.voxel.terrain.SceneCapture;

import dev.voxel.shader.spi.ShaderFrame;
import dev.voxel.shader.spi.PackAdapter;
import net.minecraft.client.gui.screens.Screen;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.voxel.vk.GraphExecutor;
import dev.voxel.vk.DeviceProfile;
import dev.voxel.terrain.ActorPass;
import dev.voxel.world.VoxelWorld;
import dev.voxel.world.WorldInputs;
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

import dev.voxel.vk.PipelineJob;
import dev.voxel.vk.PackSpec;
import dev.voxel.vk.GraphPlan;
import net.minecraft.network.chat.Component;
import static dev.voxel.KavoraVoxel.LOG;

/** Owns resources for one RenderPearl device. All methods run on the render thread. */
public final class PackRenderer implements PackAdapter {
    final PackCatalog catalog;
    private final GraphPlan plan;
    private final PackSpec spec;
    private final WorldInputs worldInputs;
    private final boolean capture,useDistant;
    private final ByteBuffer uniforms;
    private boolean started;

    public PackRenderer() { this(null); }

    PackRenderer(String requested) {
        catalog=new PackCatalog(requested);
        plan=catalog.plan;
        spec=plan==null?null:plan.spec;
        worldInputs=spec==null?null:new WorldInputs(spec);
        capture=spec!=null && spec.capture!=null;
        useDistant=spec!=null && spec.distant() && DistantWindow.ENABLED;
        uniforms=plan==null?null:ByteBuffer.allocateDirect(560+plan.parameterBytes()).order(ByteOrder.nativeOrder());
    }

    private final Matrix4f current = new Matrix4f(), previous = new Matrix4f(), inverse = new Matrix4f();
    private final SceneCapture scene = SceneCapture.INSTANCE;
    private GraphExecutor compute;
    private ClientLevel level;
    private Skybox skybox;
    private DistantTerrain distant;
    private DistantWindow horizon;
    private boolean archiveWarning;
    private CompletableFuture<Void> archiveDrain = CompletableFuture.completedFuture(null);
    private Vec3 prevEye = Vec3.ZERO;
    private boolean history, disabled;
    private PipelineJob preparing;
    private int frame, width, height;
    private boolean wasImmersed;
    private float sunAngle, rain, prevSun, prevRain, captureOffset;
    private double prevTime;
    private double wetTime = Double.NaN;
    private float moisture;
    private final boolean dryingTest = Boolean.getBoolean("voxel.drying");
    private long previousNanos;
    private int debugView = Integer.getInteger("voxel.view", 0);
    private final float fixedTime = Float.parseFloat(System.getProperty("voxel.fixedTime", "-1"));

    private boolean capturingMeshes;

    @Override public boolean installed() { return spec!=null; }
    @Override public boolean terrainMaterials() { return capture && !disabled; }
    @Override public boolean rayGeometry() { return capturingMeshes && !disabled; }
    @Override public Exports exports() { return spec==null?Exports.COLOR:Exports.valueOf(spec.exports); }
    @Override public void openOptions(Screen parent) {
        Minecraft.getInstance().gui.setScreen(new PackScreen(parent,this));
    }
    public void reload() {
        if (catalog.selected==null) { openOptions(null); return; }
        var candidate=new PackRenderer(catalog.selected);
        if (!candidate.installed()) {
            candidate.close();
            var player=Minecraft.getInstance().player;
            if (player!=null) player.sendSystemMessage(Component.translatable("kv.packs.invalid"));
            return;
        }
        dev.voxel.ShaderLoadingScreen.prepareReplacement(null,candidate,()->dev.voxel.KavoraVoxel.SHADERS.replace(candidate));
    }
    @Override public Component stage(String key) {
        if (catalog.controls==null || key.equals("reconstruction"))
            return Component.translatableWithFallback("kv.stage."+key,key);
        return catalog.controls.text("kv.stage."+key,key);
    }
    boolean supports(String feature) {
        if (feature==null) return true;
        var profile=DeviceProfile.of(RenderSystem.tryGetDevice());
        return switch(feature) {
            case "matrix" -> compute==null ? profile!=null && profile.matrices() : compute.matrixAvailable();
            case "rays" -> DeviceProfile.raysAvailable();
            default -> false;
        };
    }

    /** Capture clients can vary declared values without writing user configuration. */
    public void preview(java.util.Map<String,Integer> changes) {
        var controls=catalog.controls;
        if (controls!=null && controls.options.keySet().containsAll(changes.keySet()))
            controls.preview(controls.saved.with(changes));
    }

    public boolean horizonReady() {
        var world = scene.localWorld();
        return (world == null || world.bricksReady()) && (horizon == null || distant.caughtUp());
    }
    public boolean capturePhaseReady() { return !history || (frame & 7) == 0; }

    /** Used only by the opt-in capture client, on the render thread. */
    public void reloadShaders(Path directory, int view) throws IOException {
        if (compute == null) throw new IllegalStateException("No active Vulkan pipeline");
        compute.reload(directory);
        debugView = view;
        history = false;
    }

    /** Exact animation sample for fixed-clock reference sequences. */
    public void setCaptureOffset(float seconds) { captureOffset = seconds; }

    @Override public PipelineJob preparePipelines() {
        if (spec==null || disabled || compute != null) return null;
        if (preparing == null) {
            var profile = DeviceProfile.of(RenderSystem.getDevice());
            if (profile == null) return null;
            preparing = new PipelineJob(spec,profile,useDistant && DistantTerrain.SURFACES);
        }
        return preparing;
    }

    @Override public void beginFrame(boolean enabled) {
        if (spec==null) return;
        if (!started && capture) dev.voxel.terrain.SceneShaders.install(spec.capture);
        started=true;
        var client = Minecraft.getInstance();
        boolean levelChanged = level != client.level;
        if (levelChanged) {
            closeDistant();
            scene.held.begin(null);
            if (level != null) ((VoxelWorld.Tracked)level).voxel$watch(null);
            scene.observe(null);
            level = client.level;
            wetTime = Double.NaN;
            moisture = 0;
            skybox = level == null ? null : level.dimensionType().skybox();
            history = false;
        }
        if (!enabled) {
            scene.begin(null,Vec3.ZERO,false,0,false);
            history = false;
        }
        if (disabled) return;
        if (catalog.controls.bind(plan.vars)) history=false;
        plan.vars.set("daylight",skybox==Skybox.OVERWORLD);
        plan.vars.set("nether",skybox==Skybox.NONE);
        plan.vars.set("end",skybox==Skybox.END);
        boolean trace=enabled && DeviceProfile.raysAvailable() && plan.trace.test();
        plan.vars.set("trace",trace);
        if (trace!=capturingMeshes) history=false;
        capturingMeshes=trace;
        if (enabled && compute == null && level != null) {
            var device = RenderSystem.getDevice();
            // Alternate entry paths and toggling the renderer in a world
            // must not turn pipeline creation into a blocking first frame.
            var job = preparePipelines();
            if (job == null || !job.done()) return;
            if (job.failed()) { disabled = true; return; }
            try {
                compute = new GraphExecutor(plan,worldInputs,useDistant,job);
                preparing = null;
                LOG.info("Shader pack {} initialized on {}", spec.id,device.getDeviceInfo().name());
            } catch (IOException | RuntimeException e) {
                LOG.error("Could not initialize shader pack, keeping base rendering", e);
                close();
                disabled = true;
                return;
            }
        }
        if (compute != null) compute.beginFrame();
    }

    @Override public void endFrame() {
        if (compute != null) compute.endFrame();
    }

    @Override public void mark(Boundary boundary) {
        if (compute != null) compute.mark(boundary);
    }

    @Override public boolean beginWorld(GameRenderer renderer) {
        var state = renderer.gameRenderState().levelRenderState;
        var camera = state.cameraRenderState;
        var target = renderer.mainRenderTarget();
        boolean active=compute!=null && level!=null && !camera.isPanoramicMode && target.hasDepth()
                && !state.renderWireframeTerrain && (!capture || (!renderer.useImprovedTransparency()
                && (camera.fogType==FogType.NONE || camera.fogType==FogType.WATER)
                && (skybox==Skybox.OVERWORLD || (skybox==Skybox.NONE && level.dimension()==Level.NETHER)
                        || (skybox==Skybox.END && level.dimension()==Level.END))));
        if (!active) {
            scene.begin(null,camera.pos,false,0,false);
            history = false;
            return false;
        }
        // Sodium suppresses the sky pass underwater. When the player
        // joins submerged, no SkyRenderer may have been created yet.
        var sky = state.skyRenderState;
        if (skybox != Skybox.OVERWORLD) {
            sunAngle=0;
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
        plan.vars.set("sunAngle",sunAngle);
        plan.vars.set("rain",rain);
        sunAngle=(float)plan.sun.get();
        if (spec.replaceSky) state.cloudColor=0;
        if (capture) scene.begin(level,camera.pos,skybox!=Skybox.NONE,sunAngle,spec.forwardLayer());
        return true;
    }

    private double sunTravel(float angle) {
        return Math.abs(Math.IEEEremainder(angle - prevSun, 2 * Math.PI));
    }

    @Override public void shade(GameRenderer renderer, ShaderFrame output) {
        if(capture) scene.end();
        var world = scene.localWorld();
        var terrain = scene.terrain;
        var held = scene.held;
        var target = renderer.mainRenderTarget();
        var state = renderer.gameRenderState().levelRenderState;
        var camera = state.cameraRenderState;
        var eye = camera.pos;
        var block = camera.blockPos;
        compute.beginWorldUpdate();
        if (worldInputs.active && (world == null || !world.currentModels())) {
            boolean islands = level.dimension() == Level.END && skybox == Skybox.END
                    && level.getMinY() == 0 && level.getHeight() == 256;
            if (!islands && (level.dimension() != Level.OVERWORLD || skybox != Skybox.OVERWORLD)) {
                // The device outlives a level. Retire the previous ring and
                // emitter bits before any reflection reads the shared buffer.
                if (useDistant) DistantWindow.invalidate(compute::uploadDistant);
            } else if (distant == null && useDistant) {
                distant = new DistantTerrain(level, islands, compute::uploadSurface,compute.surfaceBytes());
                horizon = new DistantWindow(distant, compute::uploadDistant, compute.distantBytes());
                archiveWarning = false;
            }
            world = new VoxelWorld(distant,worldInputs,compute::upload);
            scene.observe(world);
            history = false;
        }
        // Surface water evaporates over game time. Rain streaks, sky
        // and splashes keep tracking the current precipitation instead.
        double nowSeconds = (state.gameTime + (double)state.worldPartialTicks) * .05;
        if (Double.isNaN(wetTime) || nowSeconds < wetTime || (fixedTime>=0 && !dryingTest)) moisture = rain;
        else {
            plan.vars.set("moisture",moisture);
            plan.vars.set("gameDelta",nowSeconds-wetTime);
            moisture=(float)plan.wetness.get();
        }
        wetTime = nowSeconds;
        if (world!=null) world.update(level, block.getX(), block.getY(), block.getZ(), moisture > 0);

        if (output.resetHistory()) history = false;
        current.set(output.projection()).mul(camera.viewRotationMatrix);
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

        if (!capture && spec.reads(PackSpec.Input.lights)) held.begin(level);
        var mobile=spec.reads(PackSpec.Input.lights)?world.collectLights(held,renderer):null;
        if (world!=null) world.uploadPalette();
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
        int ox=world==null?block.getX():world.minX(), oy=world==null?block.getY():world.minY();
        int oz=world==null?block.getZ():world.minZ();
        uniforms.putFloat((float)(eye.x-ox)).putFloat((float)(eye.y-oy))
                .putFloat((float)(eye.z-oz)).putFloat(!valid ? 0 : world!=null && world.edited() ? -1 : 1);
        uniforms.putInt(ox).putInt(oy).putInt(oz).putInt(frame++);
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
        var precip = state.weatherRenderState;
        // A mod may extend vanilla's 3..10 block range. In that case let
        // the original renderer draw its complete weather instead.
        boolean replace = capture && spec.replaceWeather && terrain.captured() && precip.radius <= 10;
        int radius = replace && (!precip.rainColumns.isEmpty() || !precip.snowColumns.isEmpty()) ? precip.radius : 0;
        int splashes = switch (Minecraft.getInstance().options.particles().get()) {
            case MINIMAL -> 0;
            case DECREASED -> 1;
            default -> 2;
        };
        if (!plan.particles.test()) { radius=0; splashes=0; }
        var vars=plan.vars;
        vars.set("w",width); vars.set("h",height);
        vars.set("outW",output.displaySize().width()); vars.set("outH",output.displaySize().height());
        vars.set("sunY",light.y()); vars.set("lightAngle",(float)Math.atan2(light.lightX(),light.lightY()));
        vars.set("eyeX",eye.x); vars.set("eyeY",eye.y); vars.set("eyeZ",eye.z);
        vars.set("continuous",continuous); vars.set("travel",eye.distanceTo(prevEye));
        vars.set("advance",advance); vars.set("sunTravel",sunTravel(a)); vars.set("rainChange",Math.abs(prevRain-rain));
        vars.set("seconds",seconds); vars.set("lastTime",prevTime);
        vars.set("radius",radius); vars.set("splashes",splashes); vars.set("immersed",immersed);
        vars.set("captured",capture && terrain.captured()); vars.set("surface",surfaceInstances>0);
        vars.set("lab",capture && terrain.labIndex()!=null); vars.set("mobile",mobile!=null && mobile.hasRemaining());
        vars.set("reconstruct",output.temporal()==ShaderFrame.Temporal.LOADER);
        vars.set("temporal",output.temporal()!=ShaderFrame.Temporal.OFF);
        vars.set("changedSections",world==null?0:world.changedSections());
        vars.set("voxelEpoch",world==null?0:Integer.toUnsignedLong(world.revision()));
        vars.set("horizon",useDistant); vars.set("bricksChanged",world!=null && world.bricksChanged());
        int flagsOffset=uniforms.position()+8;
        int flags=0;
        uniforms.putInt(width).putInt(height).putInt(flags).putInt(debugView);
        long now = System.nanoTime();
        float elapsed = Math.clamp((now-previousNanos)*1e-9f, 0f, .25f);
        previousNanos = now;
        // A paused simulation can still render. Water advection uses game time,
        // whereas the exposure controller responds to wall-clock time.
        uniforms.putFloat(elapsed).putFloat(continuous ? 1 : 0)
                .putFloat(valid && advance > 0 && advance < .125f ? advance : 0).putFloat(ActorPass.INSTANCE.sun.phaseCode());
        prevTime = seconds;
        var jitter = output.jitter();
        uniforms.putFloat(jitter.x()).putFloat(jitter.y()).putFloat(jitter.previousX()).putFloat(jitter.previousY());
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
        if (world!=null) world.writeEditMask(uniforms);
        else for (int i=0;i<4;i++) uniforms.putLong(0);
        plan.update(uniforms);
        uniforms.putInt(flagsOffset,(int)plan.flags.get());
        uniforms.flip();
        var atlas=spec.reads(PackSpec.Input.atlas)
                ? Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).getTextureView() : null;
        history=compute.render(output,valid,elapsed,target,uniforms,mobile,scene.layers(),atlas,surfaceInstances);
        if (history && mobile!=null) ActorPass.INSTANCE.hands.prepare(held.viewLighting());
        if (history && immersed && spec.replaceWater) state.playerRenderState.waterOverlay=null;
        if (capture) scene.replaceParticles(history && replace,history && spec.replaceWater);
        if (!history) scene.observe(null);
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

    @Override public void close() {
        if (preparing != null) preparing.close();
        preparing = null;
        catalog.close();
        if (!started) return;
        started=false;
        closeDistant();
        if (compute != null) compute.close();
        scene.close();
        if (capture) dev.voxel.terrain.SceneShaders.retire();
        compute = null;
        history = false;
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
