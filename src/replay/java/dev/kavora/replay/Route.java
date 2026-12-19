package dev.kavora.replay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.kavora.replay.mixin.KeyAccess;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Tick i is simulated once. Frame samples use the client's fractional tick, not an FPS assumption. */
record Route(int version, World world, Settings settings, List<Item> items,
             List<Step> steps, List<View> views, List<Mark> marks) {
    static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    static final int VERSION = 1;

    record World(String save, String dimension, long seedId, GameType mode, long time, float rain, float thunder) {}
    record Settings(int width, int height, int distance, int simulation, int fov, boolean bob, boolean vsync,
                    int fpsLimit, List<String> packs) {}
    record Item(String id, int count) {}
    record Mark(int step, int frame, long nanos) {}
    record View(double tick, long nanos, float yaw, float pitch) {}

    record Pose(double x, double y, double z, double vx, double vy, double vz,
                float yaw, float pitch, boolean grounded, boolean flying, boolean sprint, float flySpeed) {
        static Pose capture(LocalPlayer p) {
            Vec3 v = p.getDeltaMovement();
            return new Pose(p.getX(), p.getY(), p.getZ(), v.x, v.y, v.z, p.getYRot(), p.getXRot(),
                    p.onGround(), p.getAbilities().flying, p.isSprinting(), p.getAbilities().getFlyingSpeed());
        }
    }

    // Only game actions are captured. No text input, chat, window events or general keyboard history.
    record Actions(boolean attacking, int attacks, boolean using, int uses, int swaps, int slot) {
        static Actions capture(Minecraft mc) {
            var o = mc.options;
            return new Actions(o.keyAttack.isDown(), ((KeyAccess)o.keyAttack).replay$clicks(),
                    o.keyUse.isDown(), ((KeyAccess)o.keyUse).replay$clicks(),
                    ((KeyAccess)o.keySwapOffhand).replay$clicks(), mc.player.getInventory().getSelectedSlot());
        }

        void apply(Minecraft mc) {
            var o = mc.options;
            o.keyAttack.setDown(attacking);
            ((KeyAccess)o.keyAttack).replay$setClicks(attacks);
            o.keyUse.setDown(using);
            ((KeyAccess)o.keyUse).replay$setClicks(uses);
            ((KeyAccess)o.keySwapOffhand).replay$setClicks(swaps);
        }
    }

    record Hands(String main, String off, boolean using, boolean scoping) {
        static Hands capture(LocalPlayer p) {
            return new Hands(BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem()).toString(),
                    BuiltInRegistries.ITEM.getKey(p.getOffhandItem().getItem()).toString(),
                    p.isUsingItem(), p.isScoping());
        }
    }

    record Step(Pose before, Actions actions, Input movement, int slot, CameraType perspective,
                boolean hideHud, Hands hands, float walk, double x, double y, double z) {}

    static long seedId(long seed) {
        return net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed);
    }

    static Route start(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        var save = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
        var world = new World(save, mc.level.dimension().identifier().toString(), seedId(server.overworld().getSeed()),
                mc.gameMode.getPlayerMode(), mc.level.getOverworldClockTime(),
                mc.level.getRainLevel(1), mc.level.getThunderLevel(1));
        var o = mc.options;
        var settings = new Settings(mc.getWindow().getWidth(), mc.getWindow().getHeight(), o.renderDistance().get(),
                o.simulationDistance().get(), o.fov().get(), o.bobView().get(), o.enableVsync().get(),
                o.framerateLimit().get(), List.copyOf(o.resourcePacks));
        var items = new ArrayList<Item>();
        for (int i = 0; i <= Inventory.SELECTION_SIZE; i++) {
            var stack = i == Inventory.SELECTION_SIZE ? mc.player.getOffhandItem() : mc.player.getInventory().getItem(i);
            items.add(new Item(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount()));
        }
        return new Route(VERSION, world, settings, items, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    static Route load(Path path) throws IOException {
        try (var in = Files.newBufferedReader(path)) {
            Route route = JSON.fromJson(in, Route.class);
            if (route.version != VERSION || route.steps.isEmpty() || route.items.size() != Inventory.SELECTION_SIZE + 1)
                throw new IOException("Incomplete or unsupported route: " + path);
            return route;
        }
    }
}
