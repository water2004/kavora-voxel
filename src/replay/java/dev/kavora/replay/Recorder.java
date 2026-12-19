package dev.kavora.replay;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Input;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

final class Recorder {
    final LocalPlayer player;
    final Route route;
    final long start = System.nanoTime();
    private Route.Pose before;
    private Route.Actions actions;
    private Input input;
    private long nextMessage = 2_000_000_000L;

    Recorder(Minecraft mc) {
        player = mc.player;
        route = Route.start(mc);
    }

    void actions(Minecraft mc) {
        before = Route.Pose.capture(player);
        actions = Route.Actions.capture(mc);
        input = null;
    }

    void input(Input keys) {
        input = keys;
    }

    void motion(Minecraft mc) {
        if (before == null) return;
        route.steps().add(new Route.Step(before, actions, input != null ? input : player.input.keyPresses,
                player.getInventory().getSelectedSlot(), mc.options.getCameraType(), mc.gui.hud.isHidden(),
                Route.Hands.capture(player), player.avatarState().getInterpolatedWalkDistance(1),
                player.getX(), player.getY(), player.getZ()));
        before = null;
    }

    void frame(Minecraft mc) {
        int step = route.steps().size();
        if (step == 0) return;
        long ns = System.nanoTime() - start;
        double tick = step + (double)mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        route.views().add(new Route.View(tick, ns, player.getYRot(), player.getXRot()));
        if (ns >= nextMessage) {
            Replay.message(mc, "live", duration(ns), Replay.record.getTranslatedKeyMessage());
            nextMessage = ns + 1_000_000_000L;
        }
    }

    void mark(Minecraft mc) {
        long ns = System.nanoTime() - start;
        route.marks().add(new Route.Mark(route.steps().size(), route.views().size(), ns));
        Replay.message(mc, "mark", route.marks().size(), duration(ns));
        nextMessage = ns + 2_000_000_000L;
    }

    private static String duration(long ns) {
        long seconds = ns / 1_000_000_000L;
        return "%d:%02d".formatted(seconds / 60, seconds % 60);
    }

    void save(Path directory) throws IOException {
        Files.createDirectories(directory);
        String name = "route-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".json";
        Path path = directory.resolve(name);
        var tmp = Files.createTempFile(directory, ".recording-", ".tmp");
        try {
            try (var out = Files.newBufferedWriter(tmp)) {
                Route.JSON.toJson(route, out);
            }
            Files.move(tmp, path);
        } finally {
            Files.deleteIfExists(tmp);
        }
        Replay.LOG.info("Recorded {} ticks / {} frames / {} marks to {}", route.steps().size(), route.views().size(),
                route.marks().size(), path);
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> Replay.message(mc, "saved", route.steps().size() / 20.0, name));
    }
}
