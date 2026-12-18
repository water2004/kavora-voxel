package dev.kavora.shaders.test;

import com.mojang.logging.LogUtils;
import dev.kavora.shaders.settings.CloudComparison;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.Direction;
import net.minecraft.world.Difficulty;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Development-only automated capture for a dedicated Loom game directory. */
public final class Capture {
    static final String WORLD = "VoxelScenes";
    static final long SEED = 57;
    private static final Logger LOG = LogUtils.getLogger();
    private static final String MODE = System.getProperty("voxel.scenes", "");
    private static final int SAMPLES = Integer.getInteger("voxel.samples", MODE.equals("smoke") ? 30 : 90);
    private static final boolean CHART = MODE.equals("chart");
    private static final boolean WAIT_HORIZON = CHART || Boolean.getBoolean("voxel.waitHorizon");
    private static final int GRID_X = 7, GRID_Z = 5;
    private static int stop, savedDistance;
    private static Vec3 target;
    private static final boolean ANIMATE = Boolean.getBoolean("voxel.animate");
    private static final int SETTLE = Math.clamp(Integer.getInteger("voxel.settle", 1), 1, 128);
    // Keep every simulation step, but allow motion profiling without PNG readbacks.
    private static final boolean PROFILE_MOTION = Boolean.getBoolean("voxel.profileMotion");
    private static final int BURST = Math.clamp(Integer.getInteger("voxel.burst", 1), 1, 600);
    private static final String SHADERS = System.getProperty("voxel.shaderRoot");
    private static final Path REVIEW = Path.of("voxel-review.txt");
    private static boolean idle, reviewed;
    private static final AtomicInteger PENDING = new AtomicInteger();
    // Vanilla sends one PNG compression task per frame to the unbounded
    // I/O pool. Under sustained capture this can starve mesh workers.
    // Apply backpressure to the producer instead of queuing native images.
    private static final ThreadPoolExecutor PNG = new ThreadPoolExecutor(0,
            Math.max(1,Runtime.getRuntime().availableProcessors()/4), 5, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().daemon().name("Scene PNG-",0).factory(),
            new ThreadPoolExecutor.CallerRunsPolicy());
    private static volatile IOException writeFailure;
    private static Scene[] scenes;
    private static Path world;
    private static CompletableFuture<Void> preparing;
    private static boolean built;
    private static int index, stableFrames, readyTicks, motion;
    private static long lastStep;
    private static int breakFrame = -1;
    private static long breakStart;

    public static void tick(Minecraft mc) {
        if (writeFailure!=null) throw new UncheckedIOException(writeFailure);
        if (MODE.isBlank() || !mc.isGameLoadFinished()) return;
        if (scenes == null) {
            if (mc.gui.overlay() != null || mc.level != null) return;
            scenes = switch (MODE) {
                case "chart" -> new Scene[]{Scene.MOUNTAIN};
                case "smoke" -> new Scene[]{Scene.DAYLIGHT, Scene.WATER, Scene.TORCH};
                case "survey" -> Arrays.copyOfRange(Scene.values(),Scene.HEADLAND.ordinal(),Scene.AERIE.ordinal()+1);
                case "inlet" -> new Scene[]{Scene.PRISM, Scene.BAFFLE, Scene.APERTURE, Scene.CABIN,
                    Scene.GLIDE, Scene.RAINDECK, Scene.PINES, Scene.DUSK};
                case "full" -> Scene.values();
                default -> Arrays.stream(MODE.split(","))
                    .map(s -> Scene.valueOf(s.trim().toUpperCase(Locale.ROOT))).toArray(Scene[]::new);
            };
            lastStep = System.nanoTime();
            mc.options.pauseOnLostFocus = false;
            if (!CloudComparison.MODE.isEmpty()) mc.getFramerateLimitTracker().setFramerateLimit(260);
            savedDistance = mc.options.renderDistance().get();
            int distance = Integer.getInteger("voxel.distance", CHART ? 18 : savedDistance);
            mc.options.renderDistance().set(Math.clamp(distance, 4, 32));
            launch(mc);
            return;
        }
        if (index == scenes.length) {
            if (PENDING.get() == 0) reviewOrStop(mc);
            return;
        }
        // Keep the capture workload independent of the client's AFK
        // frame limiter. Leave idle shader review sessions throttled.
        mc.getFramerateLimitTracker().onInputReceived();
        if (System.nanoTime() - lastStep > 180_000_000_000L) {
            throw new IllegalStateException("Capture timed out at scene " + index + ", screen " + mc.gui.screen());
        }
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null || mc.level == null || mc.gui.screen() != null
                || mc.gui.overlay() != null) return;
        if (mc.mouseHandler.isMouseGrabbed()) mc.mouseHandler.releaseMouse();
        Scene scene = scenes[index];
        boolean showHud = scene.held() || Boolean.getBoolean("voxel.captureHud");
        if (mc.gui.hud.isHidden() == showHud) mc.gui.hud.toggle();
        var camera = switch (scene) {
            case HAND_THIRD, HAND_BACK -> net.minecraft.client.CameraType.THIRD_PERSON_BACK;
            case HAND_FRONT -> net.minecraft.client.CameraType.THIRD_PERSON_FRONT;
            default -> net.minecraft.client.CameraType.FIRST_PERSON;
        };
        if (mc.options.getCameraType() != camera) mc.options.setCameraType(camera);
        if (preparing == null) {
            if (!server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)) {
                throw new IllegalStateException("Unexpected capture path");
            }
            // Traverse the seeded world in contiguous strips with the real
            // spectator. Never request or load chunks through a server API.
            if (ANIMATE) dev.kavora.shaders.KavoraShaders.SHADERS.active().setCaptureOffset(scene.offset(0));
            target = new Vec3(scene.x,scene.y,scene.z);
            if (CHART && stop < GRID_X*GRID_Z) {
                int row = stop/GRID_X, col = stop%GRID_X;
                if ((row & 1) != 0) col = GRID_X-1-col;
                target = new Vec3(-2047.5+352*col, 172, -1459.5+352*row);
            }
            LOG.info("Preparing voxel scene {} at {} (stop {})", scene, target, stop);
            var id = mc.player.getUUID();
            preparing = server.submit(() -> scene.prepare(server, id, target));
            return;
        }
        if (!preparing.isDone()) return;
        boolean scoped=scene.name().startsWith("SCOPE");
        mc.options.keyUse.setDown(scoped);
        if (scoped && !mc.player.isScoping()) {
            var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
            mc.player.setItemInHand(hand,new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SPYGLASS));
            mc.player.startUsingItem(hand);
        } else if (!scoped && mc.player.isScoping()) mc.player.stopUsingItem();
        if (stableFrames>0) return;
        preparing.join();
        if (mc.player.tickCount % 100 == 0) {
            LOG.info("Waiting for {} at {}, time {}, rain {}, ready ticks {}", scene, mc.player.position(),
                mc.level.getOverworldClockTime(), mc.level.getRainLevel(1), readyTicks);
        }
        if (mc.level.dimension() != scene.dimension()) return;
        if (mc.player.distanceToSqr(target) > 1) return;
        if (scene.dimension() == net.minecraft.world.level.Level.OVERWORLD) {
            if (Math.abs(mc.level.getRainLevel(1) - (scene.raining() ? 1 : 0)) > 0.02) return;
            if (!Boolean.getBoolean("voxel.clock") && mc.level.getOverworldClockTime() != scene.time) return;
        }
        int cx = mc.player.chunkPosition().x(), cz = mc.player.chunkPosition().z();
        int radius = Math.clamp((mc.options.renderDistance().get() - 1) / 2, 1, 3);
        if (WAIT_HORIZON) radius = Math.max(2, mc.options.getEffectiveRenderDistance() - 1);
        for (int z = cz - radius; z <= cz + radius; z++) {
            for (int x = cx - radius; x <= cx + radius; x++) {
                if (WAIT_HORIZON && (x-cx)*(x-cx) + (z-cz)*(z-cz) > radius*radius) continue;
                // ClientLevel.hasChunk() always returns true on 26.3.
                if (mc.level.getChunkSource().getChunkNow(x, z) == null) return;
            }
        }
        if (scene == Scene.PIGMENT && !built) {
            built = true;
            preparing = server.submit(() -> Scene.optics(server.overworld()));
            return;
        }
        if (scene.name().startsWith("LAMP_") && !built) {
            built = true;
            preparing = server.submit(() -> Scene.lamps(server.overworld()));
            return;
        }
        if (scene.name().startsWith("SHADE_")) {
            if (!built) {
                built = true;
                preparing = server.submit(() -> scene.courtyard(server.overworld()));
                return;
            }
            // Server completion can precede the client's block updates.
            if (!scene.courtyardReady(mc.level)) return;
        }
        if (scene.name().startsWith("CONE_") && !built) {
            built = true;
            preparing = server.submit(() -> Scene.cone(server.overworld()));
            return;
        }
        if (scene.needsLakeHouse()) {
            // The whole fixture fits within one chunk of each camera. Never synchronously
            // generate server chunks by writing blocks immediately after a far teleport.
            if (!built) {
                built = true;
                preparing = server.submit(() -> LakeHouse.build(server.overworld(), scene));
                return;
            }
            if (!LakeHouse.ready(mc.level, scene)) return;
        }
        if (scene.pier()) {
            if (!built) {
                built = true;
                preparing = server.submit(() -> Pier.build(server.overworld(), scene));
                return;
            }
            if (!Pier.ready(mc.level, scene)) return;
        }
        if (scene.lavaRadius() >= 0) {
            if (!built) {
                built = true;
                preparing = server.submit(() -> scene.foundry(server.overworld()));
                return;
            }
            for (int r = 0; r <= 4; r++) {
                var pos = Scene.BASIN.offset(r, 0, 0);
                if (mc.level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.LAVA) != (r <= scene.lavaRadius())) return;
            }
            if (mc.level.getBlockState(Scene.BASIN.above()).isAir() == (scene == Scene.CAPPED)) return;
        }
        if (scene.pasture()) {
            if (!built) {
                built = true;
                preparing = server.submit(() -> Pasture.build(server.overworld()));
                return;
            }
            if (!Pasture.ready(mc.level)) return;
        }
        if (CHART && stop < GRID_X*GRID_Z) {
            if (++readyTicks > 2 && dev.kavora.shaders.KavoraShaders.SHADERS.active().horizonReady()) {
                stop++;
                readyTicks = 0;
                preparing = null;
                lastStep = System.nanoTime();
            }
            return;
        }
        readyTicks++;
    }

    // Optional developer loop. A request contains only a view number and a
    // comma-separated list of predefined scenes. No external commands are run.
    private static void reviewOrStop(Minecraft mc) {
        if (!idle) {
            mc.options.keyUse.setDown(false);
            if (mc.player!=null && mc.player.isScoping()) mc.player.stopUsingItem();
            LOG.info("Voxel capture completed");
            idle = true;
            if (SHADERS != null) mc.getFramerateLimitTracker().setFramerateLimit(10);
        }
        if (SHADERS == null || System.nanoTime() - lastStep > 300_000_000_000L) {
            mc.options.renderDistance().set(savedDistance);
            mc.stop();
            return;
        }
        if (!Files.isRegularFile(REVIEW)) return;
        try {
            String command = Files.readString(REVIEW).trim();
            Files.delete(REVIEW);
            if (command.equals("quit")) {
                mc.options.renderDistance().set(savedDistance);
                mc.stop();
                return;
            }
            String[] parts = command.split(" +", 2);
            int view = Integer.parseInt(parts[0]);
            var next = Arrays.stream(parts[1].split(","))
                .map(s -> Scene.valueOf(s.trim().toUpperCase(Locale.ROOT))).toArray(Scene[]::new);
            dev.kavora.shaders.KavoraShaders.SHADERS.active().reloadShaders(Path.of(SHADERS), view);
            // Exercise a real model/atlas replacement between matched takes.
            if (!reviewed && Boolean.getBoolean("voxel.reloadPacks")) {
                LOG.info("Reloading game resources before the second capture");
                mc.reloadResourcePacks();
            }
            mc.getFramerateLimitTracker().setFramerateLimit(mc.options.framerateLimit().get());
            mc.getFramerateLimitTracker().onInputReceived();
            scenes = next;
            index = 0;
            lastStep = System.nanoTime();
            reviewed = true;
            idle = false;
        } catch (IOException | RuntimeException e) {
            LOG.error("Voxel review failed", e);
        }
    }

    private static void launch(Minecraft mc) {
        world = mc.getLevelSource().getLevelPath(WORLD).toAbsolutePath().normalize();
        Path marker = world.resolve(".voxeltest-57");
        System.setProperty("voxel.scene", "warmup");
        var flows = mc.createWorldOpenFlows();
        try {
            if (Files.exists(world)) {
                if (!Files.isRegularFile(marker) || Files.isSymbolicLink(world)) {
                    throw new IllegalStateException("Refusing to use existing world " + world);
                }
                if (Files.exists(world.resolve("level.dat"))) {
                    flows.openWorld(WORLD, mc::stop);
                    return;
                }
            } else {
                Files.createDirectory(world);
                Files.createFile(marker);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var difficulty = new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false);
        var settings = new LevelSettings(WORLD, GameType.CREATIVE, difficulty, true, WorldDataConfiguration.DEFAULT);
        flows.createFreshLevel(WORLD, settings, new WorldOptions(SEED, true, false),
            WorldPresets::createNormalWorldDimensions, mc.gui.screen());
    }

    public static void beforeExtract(Minecraft mc) {
        if (scenes != null && index < scenes.length && scenes[index].pasture() && built && mc.level != null)
            Pasture.pose(mc, scenes[index] == Scene.STROLL ? motion : -1);
    }

    public static void afterExtract(Minecraft mc) {
        if (scenes == null || index >= scenes.length || mc.level == null) return;
        Scene shot = scenes[index];
        // Keep the camera fixed. STARCLOCK isolates celestial drift at night.
        // The horizon scans also exercise the handoff between sun and moon.
        float angle;
        switch (shot) {
            case STARCLOCK -> angle = 176f + .03f * motion;
            case DAWN_SCAN -> angle = 258f + .1f * motion;
            case DUSK_SCAN -> angle = 78f + .1f * motion;
            default -> { return; }
        }
        var sky = mc.gameRenderer.gameRenderState().levelRenderState.skyRenderState;
        sky.sunAngle = (float)Math.toRadians(angle);
        sky.moonAngle = sky.sunAngle + (float)Math.PI;
    }

    private static String interpolatedFile;

    public static void captureInterpolated(java.util.List<? extends com.mojang.blaze3d.pipeline.RenderTarget> targets) {
        if (interpolatedFile == null) return;
        for (int i=0;i<targets.size();i++) {
            String prefix=targets.size()==1 ? "middle_" : "middle"+(i+1)+"_";
            PENDING.incrementAndGet();
            Screenshot.grab(Minecraft.getInstance().gameDirectory,prefix+interpolatedFile,targets.get(i),1,result -> PENDING.decrementAndGet());
        }
        interpolatedFile = null;
    }

    public static void afterRender(Minecraft mc) {
        interpolatedFile = null;
        if (scenes == null || index >= scenes.length || mc.level == null || mc.player == null ||
            mc.gui.screen() != null || mc.gui.overlay() != null || readyTicks < (index == 0 && !reviewed ? 60 : 24)) return;
        Scene scene = scenes[index];
        if (CHART && stop < GRID_X*GRID_Z) return;
        if (WAIT_HORIZON && (stableFrames==0 || scene==Scene.LOD_RETURN && (motion==480 || motion==960)) &&
                !dev.kavora.shaders.KavoraShaders.SHADERS.active().horizonReady()) return;
        // Start matched camera paths at the same jitter phase, independent
        // of how long terrain loading and shader compilation took.
        if (stableFrames==0 && !dev.kavora.shaders.KavoraShaders.SHADERS.active().capturePhaseReady()) return;
        String name = scene.name().toLowerCase(Locale.ROOT);
        if (stableFrames++ == 0) {
            if (scene.name().startsWith("SCOPE")) {
                if (!mc.player.isScoping()) throw new IllegalStateException("Spyglass released before capture");
                LOG.info("Spyglass FOV {}", mc.gameRenderer.mainCamera().getFov());
            }
            LOG.info("Sampling voxel scene {} at {} ticks, rain {}", name,
                mc.level.getOverworldClockTime(), mc.level.getRainLevel(1));
            System.setProperty("voxel.scene", name);
        }
        if (stableFrames <= SAMPLES) {
            if (!CloudComparison.MODE.isEmpty()) {
                String file=CloudComparison.sample(name,stableFrames-1,SAMPLES/4);
                if (file!=null) {
                    PENDING.incrementAndGet();
                    Screenshot.grab(mc.gameDirectory,file,mc.gameRenderer.mainRenderTarget(),1,
                            result -> PENDING.decrementAndGet());
                }
            }
            if (scene == Scene.EDIT && (stableFrames == SAMPLES/4 || stableFrames == 3*SAMPLES/4)) {
                var server = mc.getSingleplayerServer();
                boolean light = stableFrames == SAMPLES/4;
                LOG.info("Editing both torches at sample {}, enabled {}", stableFrames, light);
                server.execute(() -> Scene.lodge(server.overworld(), light));
            }
            // Exercise page recycling and section upload without screenshot readbacks in the sample.
            if (scene == Scene.FLIGHT) {
                float t = stableFrames / (float) SAMPLES;
                mc.player.snapTo(scene.x + t*54, scene.y - t*10, scene.z + t*31, scene.yaw + t*47, scene.pitch);
            }
            return;
        }

        int duration = switch (scene) {
            case CLOUD_PAN, SHADE_PULL -> BURST;
            case MOTION, SHOREPAN, GLIDE, CLOUD_GLIDE -> 60;
            case DIVE, PASSAGE, SWITCH, TORCH_BREAK -> 180;
            case HAND_SWAP, HAND_WALK -> 120;
            case DAWN_SCAN, DUSK_SCAN -> 240;
            case STARCLOCK -> 120;
            case LOD_RETURN -> 961;
            case TRANSIT -> 480;
            case STROLL, CROSSING, PAN_METAL -> 120;
            default -> scene.sweep == null ? BURST : 180;
        };
        // Optional static reference at each pose on exactly the same camera path.
        boolean followPath = scene.sweep != null || scene == Scene.DIVE || scene == Scene.PAN_METAL || scene == Scene.MOTION
                || scene == Scene.SHOREPAN || scene == Scene.GLIDE
                || scene == Scene.STROLL || scene == Scene.CLOUD_GLIDE || scene == Scene.CROSSING
                || scene == Scene.DAWN_SCAN || scene == Scene.DUSK_SCAN || scene == Scene.STARCLOCK;
        if ((followPath || ANIMATE) && (stableFrames-SAMPLES-1)%SETTLE != 0) return;
        boolean sequence = duration > 1;
        if (motion==0) System.setProperty("voxel.scene", sequence && PROFILE_MOTION ? name+"_motion" : "warmup");
        if (scene == Scene.TORCH_BREAK && breakFrame >= 0) {
            var world = dev.kavora.shaders.terrain.SceneCapture.INSTANCE.localWorld();
            if (world != null && world.presentedState(Scene.torch(breakFrame == 110)).isAir()) {
                LOG.info("Torch mesh removed at frame {} after {} frames, {} ms, {} captures pending",
                        motion, motion-breakFrame, (System.nanoTime()-breakStart)/1_000_000, PENDING.get());
                breakFrame = -1;
            }
        }
        if ((!sequence || !PROFILE_MOTION) && (scene!=Scene.LOD_RETURN || motion%60==0) && (scene!=Scene.HAND_WALK || motion%6==0)) {
            PENDING.incrementAndGet();
            String file = sequence ? String.format(Locale.ROOT, "%s-%03d.png", name, motion) : name + ".png";
            if (Boolean.getBoolean("voxel.interpolation")) interpolatedFile = file;
            if (sequence) {
                Path path = mc.gameDirectory.toPath().resolve(Screenshot.SCREENSHOT_DIR).resolve(file);
                Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> PNG.execute(() -> {
                    try (image) {
                        Files.createDirectories(path.getParent());
                        image.writeToFile(path);
                    } catch (IOException error) {
                        writeFailure = error;
                    } finally {
                        PENDING.decrementAndGet();
                    }
                }));
            } else {
                Screenshot.grab(mc.gameDirectory, file, mc.gameRenderer.mainRenderTarget(), 1, result -> {
                    LOG.info("Voxel capture {}", result.getString());
                    PENDING.decrementAndGet();
                });
            }
        }
        if (sequence && ++motion < duration) {
            if (ANIMATE) dev.kavora.shaders.KavoraShaders.SHADERS.active().setCaptureOffset(scene.offset(motion));
            if ((!followPath && !ANIMATE) || SETTLE == 1) mc.getFramerateLimitTracker().setFramerateLimit(60);
            mc.getFramerateLimitTracker().onInputReceived();
            float t = motion / (float)(duration-1);
            if (scene==Scene.HAND_WALK) {
                if (motion%30==0) LOG.info("Walk sample {} at {}, bob {}",motion,mc.player.position(),
                        mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState.entityRenderState.bob);
                mc.options.keyUp.setDown(true);
            } else if (scene==Scene.LOD_RETURN) {
                // Traverse a whole archive region and return to the same view.
                double blocks=Math.min(384,Math.min(motion,900-motion));
                mc.player.snapTo(scene.x + Math.max(0,blocks),scene.y,scene.z,scene.yaw,scene.pitch);
            } else if (scene.sweep != null) {
                var move = scene.sweep;
                mc.player.snapTo(scene.x + move.dx()*t, scene.y + move.dy()*t, scene.z + move.dz()*t,
                        scene.yaw + move.yaw()*t, scene.pitch + move.pitch()*t);
            } else if (scene == Scene.HAND_SWAP) {
                if (motion == 20) mc.player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
                if (motion == 45 || motion == 80) {
                    var stack = motion == 45 ? net.minecraft.world.item.ItemStack.EMPTY :
                            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SOUL_TORCH);
                    mc.player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
                }
            } else if (scene == Scene.TORCH_BREAK) {
                // Exercise client prediction as well as SWITCH's server packets.
                if (motion == 35 || motion == 105) Scene.animateTorches(mc.level);
                if (motion == 40 || motion == 110) {
                    var pos = Scene.torch(motion == 110);
                    if (mc.level.getBlockState(pos).isAir() || !mc.gameMode.startDestroyBlock(pos, Direction.NORTH)
                            || !mc.level.getBlockState(pos).isAir()) throw new IllegalStateException("Failed to break " + pos);
                    breakFrame = motion;
                    breakStart = System.nanoTime();
                    LOG.info("Predicted torch break at {} before frame {}", pos, motion);
                }
            } else if (scene == Scene.SWITCH) {
                if (motion == 95) Scene.animateTorches(mc.level);
                if (motion == 20 || motion == 100) {
                    var server = mc.getSingleplayerServer();
                    boolean light = motion == 20;
                    server.execute(() -> Scene.lodge(server.overworld(), light));
                }
            } else if (scene == Scene.DIVE) {
                float a = t*t*(3-2*t);
                mc.player.snapTo(scene.x+4*t, scene.y-10*a, scene.z-.5*t, scene.yaw+22*a, scene.pitch-91*a);
            } else if (scene == Scene.PASSAGE) {
                // Turn away from the sky without a hard cut or change in time of day.
                float a = Math.clamp((motion-10)/80f, 0f, 1f);
                a = a*a*(3-2*a);
                mc.player.snapTo(scene.x+2*a, scene.y, scene.z-4*a, scene.yaw+145*a, scene.pitch);
            } else if (scene == Scene.PAN_METAL) {
                mc.player.snapTo(scene.x, scene.y, scene.z + 6*t, scene.yaw - 38*t, scene.pitch);
            } else if (scene == Scene.CROSSING) {
                mc.player.snapTo(scene.x + t*60, scene.y - t*12, scene.z + t*9, scene.yaw + 13*t, scene.pitch);
            } else if (scene == Scene.CLOUD_GLIDE) {
                mc.player.snapTo(scene.x + t*30, scene.y + t*37, scene.z + t*25, scene.yaw + 17*t, scene.pitch);
            } else if (scene == Scene.GLIDE) {
                // The eaves and lamps stay above the top edge while their reflection crosses the image.
                mc.player.snapTo(scene.x, scene.y, scene.z + 10 * t, scene.yaw, scene.pitch);
            } else if (scene == Scene.SHOREPAN) {
                mc.player.snapTo(scene.x, scene.y, scene.z, scene.yaw + 24 * t, scene.pitch);
            } else if (scene == Scene.MOTION) {
                mc.player.snapTo(scene.x + 3 * t, scene.y, scene.z - 2 * t, scene.yaw + 40 * t, scene.pitch);
            }
            return;
        }
        if (ANIMATE) dev.kavora.shaders.KavoraShaders.SHADERS.active().setCaptureOffset(0);
        if (sequence && PROFILE_MOTION) System.setProperty("voxel.scene", "warmup");
        breakFrame = -1;
        if (sequence) mc.getFramerateLimitTracker().setFramerateLimit(mc.options.framerateLimit().get());
        index++;
        if (scene==Scene.HAND_WALK) {
            mc.options.keyUp.setDown(false);
            LOG.info("Walk ended at {}, bob {}",mc.player.position(),
                    mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState.entityRenderState.bob);
        }
        stableFrames = readyTicks = motion = 0;
        built = false;
        preparing = null;
        lastStep = System.nanoTime();
    }
}
