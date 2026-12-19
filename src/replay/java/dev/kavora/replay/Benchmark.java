package dev.kavora.replay;

import dev.kavora.replay.mixin.KeyAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec2;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

final class Benchmark {
    private static final String WORLD = "ReplayCopy";
    private final Route route;
    private final Path directory;
    private final Path world;
    private final ReplayInput input = new ReplayInput();
    private final ArrayList<Frame> frames = new ArrayList<>();
    private final double[] deviations;
    private final Route.Hands[] hands;
    private final boolean screenshots = Boolean.getBoolean("kavora.replay.screenshots");
    private final AtomicInteger pending = new AtomicInteger();
    private int captured;
    private boolean opened, started, finished;
    private CompletableFuture<Void> prepared;
    private int warmup, index, nextView, marker;
    private long deadline;
    private Route.Step step;

    Benchmark(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
        world = this.directory.resolve("saves").resolve(WORLD);
        if (!Files.isRegularFile(world.resolve(".kavora-replay-copy")) || Files.isSymbolicLink(world))
            throw new IllegalStateException("Use tools/replay.ps1 to stage a disposable world");
        try {
            route = Route.load(directory.resolve("route.json"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        deviations = new double[route.steps().size()];
        hands = new Route.Hands[deviations.length];
        System.setProperty("voxel.scene", "warmup");
    }

    private void prepare(MinecraftServer server, UUID id) {
        if (server.isPublished() || !server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                || route.world().seedId() != Route.seedId(server.overworld().getSeed()))
            throw new IllegalStateException("Replay world or seed mismatch");
        var target = server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(route.world().dimension())));
        var player = server.getPlayerList().getPlayer(id);
        if (target == null || player == null) throw new IllegalStateException("Missing replay dimension or player");
        var clock = server.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
        server.clockManager().setPaused(clock, true);
        server.clockManager().setTotalTicks(clock, route.world().time());
        boolean rain = route.world().rain() > .5f;
        server.setWeatherParameters(rain ? 0 : Integer.MAX_VALUE, Integer.MAX_VALUE, rain, route.world().thunder() > .5f);
        player.setGameMode(route.world().mode());
        var first = route.steps().getFirst();
        var pose = first.before();
        for (int i = 0; i < route.items().size(); i++) {
            var item = route.items().get(i);
            var stack = item.count() == 0 ? ItemStack.EMPTY :
                    new ItemStack(BuiltInRegistries.ITEM.getValue(Identifier.parse(item.id())), item.count());
            player.getInventory().setItem(i == Inventory.SELECTION_SIZE ? Inventory.SLOT_OFFHAND : i, stack);
        }
        player.getInventory().setSelectedSlot(first.actions().slot());
        if (!player.teleportTo(target, pose.x(), pose.y(), pose.z(), Set.of(), pose.yaw(), pose.pitch(), true))
            throw new IllegalStateException("Could not reach start of route");
        player.getAbilities().flying = pose.flying();
        player.getAbilities().setFlyingSpeed(pose.flySpeed());
        player.onUpdateAbilities();
        player.inventoryMenu.broadcastChanges();
    }

    void tick(Minecraft mc) {
        if (finished) {
            if (pending.get() == 0) mc.stop();
            return;
        }
        if (!mc.isGameLoadFinished()) return;
        if (!opened) {
            if (mc.gui.overlay() != null || mc.level != null) return;
            if (!mc.getLevelSource().getLevelPath(WORLD).toAbsolutePath().normalize().equals(world))
                throw new IllegalStateException("Unexpected save root");
            opened = true;
            mc.options.pauseOnLostFocus = false;
            mc.options.enableVsync().set(false);
            mc.getFramerateLimitTracker().setFramerateLimit(260);
            deadline = System.nanoTime() + 180_000_000_000L;
            mc.createWorldOpenFlows().openWorld(WORLD, mc::stop);
            return;
        }
        mc.getFramerateLimitTracker().onInputReceived();
        var server = mc.getSingleplayerServer();
        boolean ready = server != null && !mc.isMultiplayerServer() && mc.level != null && mc.player != null
                && mc.gui.screen() == null && mc.gui.overlay() == null && !mc.isPaused() && mc.player.isAlive();
        if (!started) {
            if (System.nanoTime() > deadline) throw new IllegalStateException("Replay world not ready");
            if (!ready) return;
            if (prepared == null) {
                UUID id = mc.player.getUUID();
                prepared = server.submit(() -> prepare(server, id));
                return;
            }
            if (!prepared.isDone()) return;
            prepared.join();
            if (!mc.level.dimension().identifier().toString().equals(route.world().dimension())) return;
            if (!nearbyChunksLoaded(mc)) {
                warmup = 0;
                return;
            }
            // Allow the engine to settle; do not count chunk loading at spawn as measured playback.
            if (++warmup < 60) return;
            started = true;
            mc.player.input = input;
            Replay.LOG.info("Playing {} ticks with {} view samples at {}x{}", route.steps().size(),
                    route.views().size(), mc.getWindow().getWidth(), mc.getWindow().getHeight());
            System.setProperty("voxel.scene", "route");
        }
        if (!ready || mc.player.input != input || !mc.level.dimension().identifier().toString().equals(route.world().dimension()))
            throw new IllegalStateException("Route interrupted at tick " + index);
        if (index == route.steps().size()) {
            finish(mc);
            return;
        }
        step = route.steps().get(index);
        var p = mc.player;
        var pose = step.before();
        // Anchor simulation at the recorded tick boundary. Vanilla then runs collision, movement,
        // hand animation, item use, packets and chunk streaming. Never teleport once per frame.
        p.setPos(pose.x(), pose.y(), pose.z());
        look(p, pose.yaw(), pose.pitch());
        if (index == 0) {
            p.setOldPosAndRot(p.position(), pose.yaw(), pose.pitch());
            p.yBobO = p.yBob = pose.yaw();
            p.xBobO = p.xBob = pose.pitch();
        }
        p.setDeltaMovement(pose.vx(), pose.vy(), pose.vz());
        p.setOnGround(pose.grounded());
        p.setSprinting(pose.sprint());
        p.getAbilities().setFlyingSpeed(pose.flySpeed());
        if (p.getAbilities().flying != pose.flying()) {
            p.getAbilities().flying = pose.flying();
            p.onUpdateAbilities();
        }
        mc.options.setCameraType(step.perspective());
        if (mc.gui.hud.isHidden() != step.hideHud()) mc.gui.hud.toggle();
        while (marker < route.marks().size() && route.marks().get(marker).step() == index) {
            marker++;
            System.setProperty("voxel.scene", "route-mark-" + marker);
        }
    }

    private boolean nearbyChunksLoaded(Minecraft mc) {
        var p = route.steps().getFirst().before();
        var c = mc.player.chunkPosition();
        if (Math.abs(mc.player.getX() - p.x()) > 1 || Math.abs(mc.player.getZ() - p.z()) > 1) return false;
        int radius = Math.min(3, Math.max(1, mc.options.getEffectiveRenderDistance() - 1));
        for (int x = -radius; x <= radius; x++)
            for (int z = -radius; z <= radius; z++)
                if (mc.level.getChunkSource().getChunkNow(c.x() + x, c.z() + z) == null) return false;
        return true;
    }

    void actions(Minecraft mc) {
        if (step == null) return;
        step.actions().apply(mc);
        // The final tick selection includes both wheel changes and number keys.
        for (var slot : mc.options.keyHotbarSlots) ((KeyAccess)slot).replay$setClicks(0);
        mc.player.getInventory().setSelectedSlot(step.slot());
    }

    private final class ReplayInput extends ClientInput {
        @Override public void tick() {
            if (step == null) return;
            keyPresses = step.movement();
            int forward = (keyPresses.forward() ? 1 : 0) - (keyPresses.backward() ? 1 : 0);
            int left = (keyPresses.left() ? 1 : 0) - (keyPresses.right() ? 1 : 0);
            moveVector = new Vec2(left, forward).normalized();
        }
    }

    void motion(LocalPlayer p) {
        if (step == null || p.input != input) return;
        // Preserve view bob phase even if the clip started partway through a walk.
        var avatar = p.avatarState();
        avatar.addWalkDistance(step.walk() - avatar.getInterpolatedWalkDistance(1));
        hands[index] = Route.Hands.capture(p);
        deviations[index++] = Math.sqrt(p.distanceToSqr(step.x(), step.y(), step.z()));
        step = null;
    }

    private static void look(LocalPlayer p, float yaw, float pitch) {
        // Entity.turn also advances xRotO/yRotO, unlike setting a camera matrix or snapping every frame.
        p.turn((yaw - p.getYRot()) / .15f, (pitch - p.getXRot()) / .15f);
    }

    void frame(Minecraft mc) {
        if (!started || finished || index == 0) return;
        double t = index + (double)mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        var views = route.views();
        while (nextView < views.size() && views.get(nextView).tick() <= t) nextView++;
        if (!views.isEmpty()) {
            var a = views.get(Math.max(0, nextView - 1));
            var b = views.get(Math.min(nextView, views.size() - 1));
            float f = b.tick() > a.tick() ? (float)((t - a.tick()) / (b.tick() - a.tick())) : 0;
            // Mouse yaw is unbounded, so preserve rapid turns over 180 degrees.
            look(mc.player, a.yaw() + f * (b.yaw() - a.yaw()), a.pitch() + f * (b.pitch() - a.pitch()));
        }
        frames.add(new Frame(System.nanoTime(), System.currentTimeMillis(), t, marker,
                mc.player.getYRot(), mc.player.getXRot(), mc.player.getX(), mc.player.getY(), mc.player.getZ()));
    }

    private record Frame(long nanos, long unix, double tick, int mark, float yaw, float pitch, double x, double y, double z) {}

    void afterRender(Minecraft mc) {
        if (!screenshots || finished || captured == marker) return;
        captured = marker;
        pending.incrementAndGet();
        Screenshot.grab(mc.gameDirectory, "mark-" + marker + ".png", mc.gameRenderer.mainRenderTarget(), 1,
                result -> pending.decrementAndGet());
    }

    private void finish(Minecraft mc) {
        finished = true;
        System.setProperty("voxel.scene", "cooldown");
        mc.options.keyUse.setDown(false);
        mc.options.keyAttack.setDown(false);
        try (var out = Files.newBufferedWriter(directory.resolve("frames.csv"));
             var drift = Files.newBufferedWriter(directory.resolve("movement.csv"))) {
            out.write("unix_ms,tick,mark,cpu_interval_ms,yaw,pitch,x,y,z\n");
            long previous = 0;
            for (Frame f : frames) {
                out.write(String.format(Locale.ROOT, "%d,%.6f,%d,%s,%.6f,%.6f,%.6f,%.6f,%.6f%n",
                        f.unix, f.tick, f.mark, previous == 0 ? "" : Double.toString((f.nanos - previous) * 1e-6),
                        f.yaw, f.pitch, f.x, f.y, f.z));
                previous = f.nanos;
            }
            drift.write("tick,error_blocks,main_hand,off_hand,using,scoping,hands_match\n");
            for (int i = 0; i < index; i++) {
                var h = hands[i];
                drift.write((i + 1) + "," + deviations[i] + "," + h.main() + "," + h.off() + ","
                        + h.using() + "," + h.scoping() + "," + h.equals(route.steps().get(i).hands()) + "\n");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Replay.LOG.info("Finished replay: {} ticks / {} frames / {} marks", index, frames.size(), marker);
        if (pending.get() == 0) mc.stop();
    }
}
