package dev.voxel.render;

import dev.voxel.terrain.SceneCapture;
import dev.voxel.terrain.SceneShaders;
import dev.voxel.terrain.MeshCapture.Field;
import dev.voxel.vk.SceneSpec;
import dev.voxel.terrain.DynamicScene;

import dev.voxel.frame.HostSpec;
import dev.voxel.frame.PresentationFrame;
import dev.voxel.frame.WorldRenderer;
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
import net.fabricmc.loader.api.FabricLoader;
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
import dev.voxel.vk.RenderLayout;
import dev.voxel.vk.Input;
import dev.voxel.vk.GraphPlan;
import net.minecraft.network.chat.Component;
import static dev.voxel.KavoraVoxel.LOG;

/** Owns resources for one RenderPearl device. All methods run on the render thread. */
public final class VoxelRenderer implements WorldRenderer {
    private final QualityControls controls;
    private final GraphPlan plan;
    private final RenderLayout spec;
    private final WorldInputs worldInputs;
    private final DynamicScene dynamic;
    private final dev.voxel.terrain.TerrainGeometry geometry;
    private final java.util.List<Sample> samples;
    private final boolean useDistant;
    private final java.util.Set<Field> fields;
    private final FrameUniforms uniforms;
    private boolean started;

    public VoxelRenderer() {
        var loader=FabricLoader.getInstance();
        var root=loader.getModContainer(dev.voxel.KavoraVoxel.ID).orElseThrow()
                .findPath("voxel/renderer").orElseThrow();
        try {
            spec=RenderLayout.open(root);
            dev.voxel.terrain.SceneTargets.validate(spec.capture);
        } catch (IOException e) {
            throw new IllegalStateException("Incomplete Kavora Voxel renderer",e);
        }
        plan=new GraphPlan(spec);
        controls=new QualityControls(spec,loader.getConfigDir().resolve("kavora-voxel/quality.json"));
        samples=java.util.Arrays.stream(spec.jitter).map(pair -> new Sample(pair[0],pair[1])).toList();
        worldInputs=new WorldInputs(spec);
        dynamic=new DynamicScene(spec);
        geometry=new dev.voxel.terrain.TerrainGeometry(spec.reads(Input.meshChanges),spec.reads(Input.mesh));
        fields=java.util.Set.of(Field.SURFACE);
        useDistant=DistantWindow.ENABLED;
        uniforms=new FrameUniforms(plan);
        LOG.info("Kavora Voxel renderer ready ({} passes)",spec.passCount());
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
    private int frame;
    private FogType previousMedium;
    private float sunAngle, rain, prevSun, captureOffset;
    private double seconds;
    private float elapsed;
    private double previousGameTime;
    private long previousNanos;
    private final int debugView = Integer.getInteger("voxel.view", 0);
    private final float fixedTime = Float.parseFloat(System.getProperty("voxel.fixedTime", "-1"));

    private boolean capturingMeshes;

    @Override public HostSpec host() { return spec.host; }
    @Override public java.util.Set<Field> terrainFields() { return disabled ? java.util.Set.of() : fields; }
    @Override public dev.voxel.terrain.TerrainGeometry terrainGeometry() {
        return !disabled && (geometry.changes!=null || geometry.resident!=null || capturingMeshes) ? geometry : null;
    }
    @Override public java.util.List<Sample> jitter() { return samples; }
    public void openOptions(Screen parent) {
        Minecraft.getInstance().gui.setScreen(new SettingsScreen(parent,this,controls));
    }
    public void reload() {
        controls.reload();
    }
    public Component stage(String key) {
        if (key.equals("reconstruction")) return Component.translatableWithFallback("kv.stage."+key,key);
        return controls.text("kv.stage."+key,key);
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
        if (controls.options.keySet().containsAll(changes.keySet()))
            controls.preview(controls.saved.with(changes),true);
    }

    public boolean horizonReady() {
        var world = scene.localWorld();
        return (world == null || world.ready()) && (horizon == null || distant.caughtUp());
    }
    public boolean capturePhaseReady() { return !history || samples.isEmpty() || frame%samples.size()==0; }

    /** Exact animation sample for fixed-clock reference sequences. */
    public void setCaptureOffset(float seconds) { captureOffset = seconds; }

    @Override public PipelineJob preparePipelines() {
        if (disabled || compute != null) return null;
        if (preparing == null) {
            var profile = DeviceProfile.of(RenderSystem.getDevice());
            if (profile == null) return null;
            preparing = new PipelineJob(spec,profile);
        }
        return preparing;
    }

    @Override public void beginFrame(boolean enabled) {
        if (!started) SceneShaders.install(spec.capture);
        started=true;
        scene.terrain.releaseStaleMaterials();
        var client = Minecraft.getInstance();
        boolean levelChanged = level != client.level;
        if (levelChanged) {
            closeDistant();
            scene.held.begin(null);
            if (level != null) ((VoxelWorld.Tracked)level).voxel$watch(null);
            scene.observe(null);
            level = client.level;
            previousNanos = 0;
            plan.frame.newWorld(level==null ? 0 : ((dev.voxel.mixin.BiomeSeedAccess)level.getBiomeManager()).voxel$biomeZoomSeed());
            skybox = level == null ? null : level.dimensionType().skybox();
            history = false;
        }
        if (!enabled) skipWorld();
        if (disabled) return;
        if (controls.bind(plan.vars)) history=false;
        plan.vars.set("daylight",skybox==Skybox.OVERWORLD);
        plan.vars.set("nether",level!=null && level.dimension()==Level.NETHER);
        plan.vars.set("end",skybox==Skybox.END);
        boolean terrainTrace=enabled && skybox==Skybox.OVERWORLD && plan.vars.get("shadow_mode")!=0 && DeviceProfile.raysAvailable();
        plan.vars.set("trace",terrainTrace);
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
                LOG.info("Kavora Voxel initialized on {}",device.getDeviceInfo().name());
            } catch (IOException | RuntimeException e) {
                LOG.error("Could not initialize Voxel, keeping base rendering", e);
                close();
                disabled = true;
                return;
            }
        }
        if (compute != null) compute.beginFrame();
    }

    @Override public void endFrame() {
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
                && !renderer.useImprovedTransparency()
                && GraphExecutor.supports(renderer.mainRenderTarget());
    }

    @Override public void skipWorld() {
        scene.begin(null,Vec3.ZERO,false,0,null,0,1,false);
        history=false;
    }

    @Override public void beginWorld(GameRenderer renderer, PresentationFrame output) {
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
        sampleFrame(renderer,output);
        float direction=plan.frame.sun(plan.vars,sunAngle);
        scene.begin(level,camera.pos,level.dimension()!=Level.NETHER,direction,spec,
                (float)(plan.vars.get("relief_depth")*.01),(float)(plan.vars.get("normal_strength")*.01),
                plan.vars.get("relief_shadow")!=0);
        dynamic.beginFrame(renderer);
    }

    private void sampleFrame(GameRenderer renderer, PresentationFrame output) {
        var state=renderer.gameRenderState().levelRenderState;
        var camera=state.cameraRenderState;
        var eye=camera.pos;
        long now=System.nanoTime();
        boolean first=previousNanos==0;
        elapsed=first?0:(now-previousNanos)*1e-9f;
        previousNanos=now;
        double gameTime=(state.gameTime+(double)state.worldPartialTicks)*.05;
        double delta=first?0:Math.max(0,gameTime-previousGameTime);
        previousGameTime=gameTime;
        seconds=fixedTime>=0 ? (double)fixedTime+captureOffset : gameTime;

        var player=Minecraft.getInstance().player;
        var blind=player==null?null:player.getEffect(net.minecraft.world.effect.MobEffects.BLINDNESS);
        float vision=player!=null && player.hasEffect(net.minecraft.world.effect.MobEffects.NIGHT_VISION)
                ? GameRenderer.nightVisionScale(player,state.worldPartialTicks) : 0;
        int medium=switch(camera.fogType) {
            case NONE -> 0;
            case WATER -> 1;
            case LAVA -> 2;
            case POWDER_SNOW -> 3;
            case ATMOSPHERIC -> 4;
        };
        int particles=switch(Minecraft.getInstance().options.particles().get()) {
            case MINIMAL -> 0;
            case DECREASED -> 1;
            case ALL -> 2;
        };
        var frameState=plan.frame;
        frameState.viewer(medium,vision,renderer.gameRenderState().lightmapRenderState.darknessEffectScale,
                blind==null?0:blind.isInfiniteDuration()?1:Math.clamp(blind.getDuration()/20f,0,1),
                particles,state.weatherRenderState.radius);
        boolean flash=skybox==Skybox.OVERWORLD && ((dev.voxel.mixin.ClientLevelAccess)level).voxel$skyFlashTime()>0;
        float thunder=skybox==Skybox.OVERWORLD ? level.getThunderLevel(state.worldPartialTicks) : 0;
        frameState.weather(plan.vars,rain,thunder,flash,delta);
        frameState.view(eye.x,eye.y,eye.z,seconds,Math.IEEEremainder(prevSun-sunAngle,2*Math.PI),eye.distanceTo(prevEye),
                camera.fogType!=previousMedium,camera.fogType==FogType.WATER,output.temporal()!=PresentationFrame.Temporal.OFF,debugView);
        frameState.dimensions(plan.vars,output.renderSize().width(),output.renderSize().height(),
                output.displaySize().width(),output.displaySize().height(),useDistant);
    }

    @Override public boolean shade(GameRenderer renderer,PresentationFrame output,Runnable translucent) {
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
        if (world!=null) {
            world.update(level,block.getX(),block.getY(),block.getZ());
            world.biomeWeights(eye.x,eye.y,eye.z,plan.frame.biomeTarget);
        }

        if (output.resetHistory()) history = false;
        current.set(output.projection()).mul(camera.viewRotationMatrix);
        // Use the game's effective geometry radius, independent of fog mods.
        int terrainRadius = SectionPos.sectionToBlockCoord(renderer.gameRenderState().optionsRenderState.renderDistance);
        int surfaceInstances = 0;
        compute.beginDistantUpdate();
        if (horizon != null) {
            horizon.update(world, block.getX(), block.getY(), block.getZ(), output.displaySize().width(), output.displaySize().height(), current);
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
        uniforms.view(state,output,inverse,current,previous,world,prevEye,frame,history,terrainRadius);
        dynamic.precipitation(plan,state.weatherRenderState);
        plan.frame.scene(terrain.captured(),mobile!=null && mobile.hasRemaining());
        vars.set("surfaceInstances",surfaceInstances);
        vars.set("lab",terrain.labIndex()!=null);
        vars.set("worldGeneration",worldInputs.generation());
        vars.set("stateCount",world==null?0:world.stateCount());
        vars.set("geometryWords",worldInputs.geometryWords());
        vars.set("changedSections",world==null?0:world.changedSections());
        vars.set("voxelEpoch",world==null?0:Integer.toUnsignedLong(world.revision()));
        vars.set("regionChanges",world==null?0:world.regionChanges());
        vars.set("regionMoved",world!=null && world.regionMoved());
        uniforms.environment(state,level,skybox==Skybox.END && fixedTime<0,a,
                seconds,elapsed,rain,world!=null && world.edited());
        uniforms.shadowView(spec.capture.shadow,ActorPass.INSTANCE.sun.projection());
        var hands=ActorPass.INSTANCE.hands;
        hands.prepare(mobile==null?null:held.viewLighting((float)(vars.get("hand_light")*.01)));
        try {
            if (translucent!=null) translucent.run();
            dynamic.renderHands(output.displaySize().width(),output.displaySize().height());
            history=compute.render(output,history,elapsed,target,uniforms.blocks,mobile,scene.layers());
        } finally {
            scene.end();
        }
        if (!history) {
            scene.observe(null);
            return false;
        }
        hands.composed();
        uniforms.commit();
        frame++;
        previousMedium=camera.fogType;
        previous.set(current);
        prevEye = eye;
        prevSun = a;
        return history;
    }

    private void closeDistant() {
        if (distant != null) {
            if (Boolean.getBoolean("voxel.profile")) {
                LOG.info("Distant terrain captured {} restored {} pages {} pending {} rejected {}",
                    distant.captured(), distant.restored(), horizon.residency(), distant.pendingChunks(),
                    distant.rejectedRecords());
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
        if (!started) return;
        started=false;
        closeDistant();
        if (compute != null) compute.close();
        dynamic.close();
        scene.close();
        SceneShaders.retire();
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
