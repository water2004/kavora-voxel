package dev.voxel.shader.pack;

import dev.voxel.Daylight;
import dev.voxel.terrain.SceneCapture;
import dev.voxel.terrain.SceneShaders;
import dev.voxel.terrain.MeshCapture.Field;
import dev.voxel.vk.SceneSpec;
import dev.voxel.terrain.DynamicScene;

import dev.voxel.shader.spi.HostSpec;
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
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.SectionPos;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import dev.voxel.vk.PipelineJob;
import dev.voxel.vk.PackSpec;
import dev.voxel.vk.Input;
import dev.voxel.vk.GraphPlan;
import net.minecraft.network.chat.Component;
import static dev.voxel.KavoraVoxel.LOG;

/** Owns resources for one RenderPearl device. All methods run on the render thread. */
public final class PackRenderer implements PackAdapter {
    final PackCatalog catalog;
    private final GraphPlan plan;
    private final PackSpec spec;
    private final WorldInputs worldInputs;
    private final DynamicScene dynamic;
    private final dev.voxel.terrain.TerrainGeometry geometry;
    private final java.util.List<Sample> samples;
    private final boolean capture,useDistant;
    private final java.util.Set<Field> fields;
    private final FrameUniforms uniforms;
    private boolean started;

    public PackRenderer() { this(null); }

    PackRenderer(String requested) {
        catalog=new PackCatalog(requested);
        plan=catalog.plan;
        spec=plan==null?null:plan.spec;
        samples=spec==null?java.util.List.of():java.util.Arrays.stream(spec.jitter)
                .map(pair -> new Sample(pair[0],pair[1])).toList();
        worldInputs=spec==null?null:new WorldInputs(spec);
        dynamic=new DynamicScene(spec);
        geometry=new dev.voxel.terrain.TerrainGeometry(spec!=null && spec.reads(Input.meshChanges),
                spec!=null && spec.reads(Input.mesh));
        capture=spec!=null && spec.capture!=null;
        var requestedFields=java.util.EnumSet.noneOf(Field.class);
        if (capture) {
            if (spec.capture.tagged()) requestedFields.add(Field.SURFACE);
            for (var stage:java.util.List.of(SceneSpec.Stage.opaque,SceneSpec.Stage.translucent))
                if (spec.capture.attributes(stage).contains(SceneSpec.Attribute.QuadMidUV))
                    requestedFields.add(Field.QUAD_MID_UV);
        }
        fields=java.util.Set.copyOf(requestedFields);
        useDistant=spec!=null && spec.distant() && DistantWindow.ENABLED;
        uniforms=plan==null?null:new FrameUniforms(plan);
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
    private FogType previousMedium;
    private float sunAngle, rain, prevSun, prevRain, captureOffset;
    private double prevTime, seconds;
    private float elapsed, advance;
    private double previousGameTime, wallSeconds, moisture;
    private long previousNanos;
    private int debugView = Integer.getInteger("voxel.view", 0);
    private final float fixedTime = Float.parseFloat(System.getProperty("voxel.fixedTime", "-1"));

    private boolean capturingMeshes;

    @Override public boolean installed() { return spec!=null; }
    @Override public HostSpec host() { return spec==null ? HostSpec.VANILLA : spec.host; }
    @Override public java.util.Set<Field> terrainFields() { return disabled ? java.util.Set.of() : fields; }
    @Override public dev.voxel.terrain.TerrainGeometry terrainGeometry() {
        return !disabled && (geometry.changes!=null || geometry.resident!=null || capturingMeshes) ? geometry : null;
    }
    @Override public java.util.List<Sample> jitter() { return samples; }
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
        return profile!=null && profile.property(feature,batchAvailable())!=0;
    }

    private boolean batchAvailable() {
        return compute==null ? spec.hasBatch() : compute.matrixAvailable();
    }

    /** Capture clients can vary declared values without writing user configuration. */
    public void preview(java.util.Map<String,Integer> changes) {
        var controls=catalog.controls;
        if (controls!=null && controls.options.keySet().containsAll(changes.keySet()))
            controls.preview(controls.saved.with(changes));
    }

    public boolean horizonReady() {
        var world = scene.localWorld();
        return (world == null || world.ready()) && (horizon == null || distant.caughtUp());
    }
    public boolean capturePhaseReady() { return !history || samples.isEmpty() || frame%samples.size()==0; }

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
            preparing = new PipelineJob(spec,profile);
        }
        return preparing;
    }

    @Override public void beginFrame(boolean enabled) {
        if (spec==null) return;
        if (!started && capture) SceneShaders.install(spec.capture,plan.sceneParameterBytes()!=0);
        started=true;
        var client = Minecraft.getInstance();
        boolean levelChanged = level != client.level;
        if (levelChanged) {
            closeDistant();
            scene.held.begin(null);
            if (level != null) ((VoxelWorld.Tracked)level).voxel$watch(null);
            scene.observe(null);
            level = client.level;
            previousNanos = 0;
            wallSeconds = 0;
            skybox = level == null ? null : level.dimensionType().skybox();
            history = false;
        }
        if (!enabled) skipWorld();
        if (disabled) return;
        if (catalog.controls.bind(plan.vars)) history=false;
        if (!spec.params.device.isEmpty()) {
            var profile=DeviceProfile.of(RenderSystem.tryGetDevice());
            boolean batch=batchAvailable();
            spec.params.device.forEach((name,path) -> plan.vars.set(name,profile==null?0:profile.property(path,batch)));
        }
        plan.vars.set("daylight",skybox==Skybox.OVERWORLD);
        plan.vars.set("nether",skybox==Skybox.NONE);
        plan.vars.set("end",skybox==Skybox.END);
        boolean trace=enabled && spec.reads(Input.acceleration) && DeviceProfile.raysAvailable() && plan.trace.test();
        plan.vars.set("trace",trace);
        boolean terrainTrace=trace && spec.terrainRays();
        if (terrainTrace!=capturingMeshes) {
            history=false;
            if (terrainTrace) geometry.requestRefresh();
        }
        capturingMeshes=terrainTrace;
        if (enabled && compute == null && level != null) {
            var device = RenderSystem.getDevice();
            // Alternate entry paths and toggling the renderer in a world
            // must not turn pipeline creation into a blocking first frame.
            var job = preparePipelines();
            if (job == null || !job.done()) return;
            if (job.failed()) { disabled = true; return; }
            try {
                compute = new GraphExecutor(plan,worldInputs,geometry,dynamic,useDistant,job);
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
        SceneShaders.endFrame();
        dynamic.endFrame();
        if (compute != null) compute.endFrame();
    }

    @Override public void mark(Boundary boundary) {
        if (compute != null) compute.mark(boundary);
    }

    @Override public boolean canRender(GameRenderer renderer) {
        var state=renderer.gameRenderState().levelRenderState;
        return compute!=null && !disabled && level!=null && !state.cameraRenderState.isPanoramicMode
                && !state.renderWireframeTerrain
                && (!renderer.useImprovedTransparency() || (!capture && !spec.host.needsWorldPass()))
                && GraphExecutor.supports(renderer.mainRenderTarget());
    }

    @Override public void skipWorld() {
        scene.begin(null,Vec3.ZERO,false,0,false);
        history=false;
    }

    @Override public void beginWorld(GameRenderer renderer, ShaderFrame output) {
        var state = renderer.gameRenderState().levelRenderState;
        var camera = state.cameraRenderState;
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
        catalog.values.sample(plan,renderer,level);
        plan.vars.set("sunAngle",sunAngle);
        plan.vars.set("rain",rain);
        sunAngle=(float)plan.sun.get();
        sampleFrame(renderer,output);
        if (capture) {
            scene.begin(level,camera.pos,skybox!=Skybox.NONE,sunAngle,spec.forwardLayer());
            uniforms.scene(plan);
            SceneShaders.sampleFrom(compute.beginScene(!history || output.resetHistory()));
        }
        else if (spec.reads(Input.lights)) scene.held.begin(level);
        dynamic.beginFrame(renderer);
    }

    private void sampleFrame(GameRenderer renderer, ShaderFrame output) {
        var state=renderer.gameRenderState().levelRenderState;
        var camera=state.cameraRenderState;
        var eye=camera.pos;
        // Pack expressions can use either simulation time or the render clock.
        // Neither clock depends on TAA validity, camera cuts or time of day.
        long now=System.nanoTime();
        boolean first=previousNanos==0;
        elapsed=first?0:(now-previousNanos)*1e-9f;
        previousNanos=now;
        wallSeconds+=elapsed;
        double gameTime=(state.gameTime+(double)state.worldPartialTicks)*.05;
        var vars=plan.vars;
        vars.set("wallDelta",elapsed);
        vars.set("wallSeconds",fixedTime>=0 ? fixedTime+captureOffset : wallSeconds);
        vars.set("gameDelta",first?0:Math.max(0,gameTime-previousGameTime));
        previousGameTime=gameTime;
        vars.set("moisture",first?rain:moisture);
        moisture=plan.wetness.get();
        vars.set("moisture",moisture);
        var light=Daylight.at(sunAngle);
        seconds=fixedTime>=0 ? (double)fixedTime+captureOffset : gameTime;
        advance=(float)(seconds-prevTime);
        vars.set("w",output.renderSize().width()); vars.set("h",output.renderSize().height());
        vars.set("outW",output.displaySize().width()); vars.set("outH",output.displaySize().height());
        vars.set("sunY",light.y()); vars.set("lightAngle",(float)Math.atan2(light.lightX(),light.lightY()));
        vars.set("eyeX",eye.x); vars.set("eyeY",eye.y); vars.set("eyeZ",eye.z);
        vars.set("travel",eye.distanceTo(prevEye));
        vars.set("advance",advance); vars.set("sunTravel",sunTravel(sunAngle)); vars.set("rainChange",Math.abs(prevRain-rain));
        vars.set("seconds",seconds); vars.set("lastTime",prevTime);
        vars.set("immersed",camera.fogType==FogType.WATER);
        vars.set("reconstruct",output.temporal()==ShaderFrame.Temporal.LOADER);
        vars.set("temporal",output.temporal()!=ShaderFrame.Temporal.OFF);
        vars.set("horizon",useDistant);
        vars.set("debugView",debugView);
    }

    private double sunTravel(float angle) {
        return Math.abs(Math.IEEEremainder(angle - prevSun, 2 * Math.PI));
    }

    @Override public boolean shade(GameRenderer renderer,ShaderFrame output,Runnable translucent) {
        if (translucent!=null && !plan.interleaves(SceneSpec.Stage.translucent)) {
            translucent.run();
            translucent=null;
        }
        dynamic.finish(plan);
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
        var vars=plan.vars;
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

        var mobile=spec.reads(Input.lights)?world.collectLights(held,renderer):null;
        compute.endWorldUpdate(distant == null ? 0 : distant.pendingChunks());

        current.invert(inverse);
        float a = sunAngle;
        boolean continuous = history && width == target.width && height == target.height
                && eye.distanceToSqr(prevEye) < 16
                && sunTravel(a) < .04;
        boolean valid = continuous && camera.fogType==previousMedium;
        previousMedium=camera.fogType;
        width = target.width;
        height = target.height;
        uniforms.view(state,output,inverse,current,previous,world,prevEye,frame++,valid,terrainRadius);
        var light=Daylight.at(a);
        dynamic.precipitation(plan,state.weatherRenderState);
        vars.set("continuous",continuous);
        vars.set("captured",capture && terrain.captured()); vars.set("surface",surfaceInstances>0);
        vars.set("surfaceInstances",surfaceInstances);
        vars.set("lab",capture && terrain.labIndex()!=null); vars.set("mobile",mobile!=null && mobile.hasRemaining());
        vars.set("meshGeneration",geometry.generation());
        vars.set("meshChanges",geometry.count());
        vars.set("meshQuads",geometry.quads());
        vars.set("worldGeneration",worldInputs.generation());
        vars.set("stateCount",world==null?0:world.stateCount());
        vars.set("geometryWords",worldInputs.geometryWords());
        vars.set("changedSections",world==null?0:world.changedSections());
        vars.set("voxelEpoch",world==null?0:Integer.toUnsignedLong(world.revision()));
        vars.set("regionChanges",world==null?0:world.regionChanges());
        vars.set("regionMoved",world!=null && world.regionMoved());
        prevTime=seconds;
        uniforms.environment(state,level,skybox==Skybox.END && fixedTime<0,light,a,
                continuous && skybox==Skybox.OVERWORLD ? prevSun-a : 0,seconds,elapsed,
                valid && advance>0 && advance<.125f ? advance : 0,rain,(float)moisture,continuous,
                world!=null && world.edited());
        if (capture) uniforms.shadowView(spec.capture.shadow,ActorPass.INSTANCE.sun.projection());
        uniforms.update(plan);
        var hands=ActorPass.INSTANCE.hands;
        if (capture) hands.prepare(mobile==null?null:held.viewLighting());
        Runnable hand=spec.handLayer()?() -> dynamic.renderHands(output.displaySize().width(),output.displaySize().height()):null;
        if (hand!=null && !plan.interleaves(SceneSpec.Stage.hand)) {
            hand.run();
            hand=null;
        }
        try {
            history=compute.render(output,valid,elapsed,target,uniforms.blocks,mobile,scene::layers,translucent,hand);
        } finally {
            if (capture) scene.end();
        }
        if (history && spec.handLayer()) hands.composed();
        if (!history) scene.observe(null);
        previous.set(current);
        prevEye = eye;
        prevSun = a;
        prevRain = rain;
        return history;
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
        dynamic.close();
        scene.close();
        if (capture) SceneShaders.retire();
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
