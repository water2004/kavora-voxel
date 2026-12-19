package dev.kavora.replay;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Input;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class Replay implements ClientModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("Kavora Replay");
    static KeyMapping record;
    private static KeyMapping mark;
    private static Recorder recording;
    private static Benchmark benchmark;

    private record Config(String directory) {}

    @Override public void onInitializeClient() {
        if (Boolean.getBoolean("kavora.replay.benchmark")) {
            benchmark = new Benchmark(FabricLoader.getInstance().getGameDir());
            ClientTickEvents.START_CLIENT_TICK.register(benchmark::tick);
            return;
        }
        var group = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("kavora-replay", "route"));
        record = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.kavora-replay.record",
                InputConstants.Type.KEYBOARD, InputConstants.KEY_F8, group));
        mark = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.kavora-replay.mark",
                InputConstants.Type.KEYBOARD, InputConstants.KEY_F9, group));
        ClientTickEvents.START_CLIENT_TICK.register(Replay::controls);
        ClientLifecycleEvents.CLIENT_STOPPING.register(Replay::stop);
    }

    static void message(Minecraft mc, String key, Object... args) {
        if (mc.level != null) mc.gui.hud.setOverlayMessage(Component.translatable("replay." + key, args), false);
    }

    private static boolean playable(Minecraft mc) {
        return mc.level != null && mc.player != null && mc.gameMode != null && mc.hasSingleplayerServer()
                && !mc.isMultiplayerServer() && mc.gui.screen() == null && mc.gui.overlay() == null
                && !mc.isPaused() && mc.getCameraEntity() == mc.player && mc.player.isAlive()
                && !mc.player.isPassenger() && mc.level.tickRateManager().runsNormally();
    }

    private static void controls(Minecraft mc) {
        boolean toggle = record.consumeClick();
        boolean marker = mark.consumeClick();
        if (recording != null && (toggle || mc.player != recording.player || !playable(mc))) {
            stop(mc);
            return;
        }
        if (toggle && mc.gui.screen() == null) {
            if (!playable(mc)) {
                message(mc, "unavailable");
                return;
            }
            recording = new Recorder(mc);
            message(mc, "start", mark.getTranslatedKeyMessage(), record.getTranslatedKeyMessage());
        }
        if (recording != null && marker) recording.mark(mc);
    }

    private static Path directory() throws IOException {
        var loader = FabricLoader.getInstance();
        Path config = loader.getConfigDir().resolve("kavora-replay.json");
        if (!Files.exists(config)) return loader.getGameDir().resolve("kavora-replays");
        try (var reader = Files.newBufferedReader(config)) {
            String directory = Route.JSON.fromJson(reader, Config.class).directory();
            if (directory.isBlank()) throw new IOException("Empty replay directory");
            return loader.getGameDir().resolve(directory).normalize();
        }
    }

    private static void stop(Minecraft mc) {
        Recorder done = recording;
        if (done == null) return;
        recording = null;
        if (done.route.steps().isEmpty()) {
            message(mc, "empty");
            return;
        }
        message(mc, "saving");
        // Non-daemon so a normal game exit cannot strand a half-written recording.
        Thread.ofPlatform().name("Kavora route writer").daemon(false).start(() -> {
            try {
                done.save(directory());
            } catch (IOException | RuntimeException error) {
                LOG.error("Cannot save replay", error);
                mc.execute(() -> message(mc, "error"));
            }
        });
    }

    public static void actions(Minecraft mc) {
        if (recording != null) recording.actions(mc);
        if (benchmark != null) benchmark.actions(mc);
    }

    public static void input(Input input) {
        if (recording != null) recording.input(input);
    }

    public static void motion(LocalPlayer player) {
        if (recording != null && recording.player == player) recording.motion(Minecraft.getInstance());
        if (benchmark != null) benchmark.motion(player);
    }

    public static void view(Minecraft mc) {
        if (recording != null && mc.player == recording.player) recording.frame(mc);
        if (benchmark != null) benchmark.frame(mc);
    }

    public static void afterRender(Minecraft mc) {
        if (benchmark != null) benchmark.afterRender(mc);
    }
}
