package dev.voxel.world;

import dev.voxel.vk.WorldGrid;
import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Per-frame, continuous lights. Neither block snapshots nor chunk meshes change as a player moves. */
public final class HeldLights {
    private record Lamp(Vec3 position, ItemLights.Source source) {}
    private final Long2ObjectOpenHashMap<Vec3> poses = new Long2ObjectOpenHashMap<>();
    private Long2ObjectOpenHashMap<Lamp> previous = new Long2ObjectOpenHashMap<>(), current = new Long2ObjectOpenHashMap<>();
    private WorldGrid grid;
    private IntArrayList[] tiles;
    private ByteBuffer data = ByteBuffer.allocateDirect(0);
    private ClientLevel level;
    private ItemLights items;
    private SubmitNodeCollector probe, prepared;
    private FirstPersonHandsAndItemsRenderState hands;
    private Vec3 main, off;
    private final ByteBuffer view = ByteBuffer.allocateDirect(2 * 32 + 16).order(ByteOrder.nativeOrder());

    public void begin(ClientLevel level) {
        poses.clear();
        view.clear().limit(0);
        hands = null;
        prepared = null;
        main = off = null;
        if (level != this.level) {
            previous.clear();
            items = null;
            this.level = level;
        }
    }

    private static long key(int player, HumanoidArm arm) {
        return ((long)player << 1) | arm.ordinal();
    }

    // The layer's display transform has already been applied to the model bounds.
    private static Vec3 center(ItemStackRenderState item, PoseStack pose) {
        AABB bounds = item.getModelBoundingBox();
        var c = bounds.getCenter();
        if (!Double.isFinite(c.lengthSqr())) c = Vec3.ZERO;
        var v = pose.last().pose().transformPosition(new Vector3f((float)c.x, (float)c.y, (float)c.z));
        return new Vec3(v.x, v.y, v.z);
    }

    public void avatar(int id, HumanoidArm arm, ItemStackRenderState item, PoseStack pose) {
        poses.put(key(id, arm), center(item, pose));
    }

    public void preparing(FirstPersonHandsAndItemsRenderState state,SubmitNodeCollector collector) {
        hands=state;
        prepared=collector;
        main=off=null;
    }

    public boolean sampling(SubmitNodeCollector collector) { return collector==prepared || probing(collector); }
    public boolean probing(SubmitNodeCollector collector) { return collector == probe; }

    public void sample(ItemStackRenderState item, PoseStack pose) {
        if (item == hands.mainHandRenderState) main = center(item, pose);
        if (item == hands.offHandRenderState) off = center(item, pose);
    }

    public ByteBuffer viewLighting(float handLight) {
        if (!view.hasRemaining()) {
            view.clear();
            while (view.hasRemaining()) view.putLong(0);
            view.flip();
        }
        view.limit(view.capacity()).putFloat(2*32,handLight);
        return view;
    }

    // The hands have their own projection and are drawn after tonemapping.
    // Use the displayed model centres here, not the wall-constrained world lights.
    private void viewLamp(Vec3 center, ItemLights.Source source) {
        if (source == null || center == null) {
            for (int i = 0; i < 4; i++) view.putLong(0);
            return;
        }
        view.putFloat((float)center.x).putFloat((float)center.y).putFloat((float)center.z).putFloat(source.level()/15f);
        color(view, source);
    }

    private static void color(ByteBuffer out, ItemLights.Source source) {
        int rgb = source.color();
        float scale = source.power()/255f;
        out.putFloat((rgb & 255)*scale).putFloat((rgb >> 8 & 255)*scale)
                .putFloat((rgb >> 16 & 255)*scale).putFloat(source.radius());
    }

    ByteBuffer collect(GameRenderer renderer, VoxelWorld world, BlockCatalog catalog) {
        if (items == null || items.catalog != catalog) {
            items = new ItemLights(catalog);
            previous.clear();
        }
        var state = renderer.gameRenderState().levelRenderState;
        var camera = state.cameraRenderState;
        var client = Minecraft.getInstance();
        Vec3 eye = camera.pos;
        float tick = state.worldPartialTicks;
        boolean firstPerson = camera.isFirstPerson && client.getCameraEntity() == client.player;
        for (Player player : level.players()) {
            if (player.isSpectator() || !player.isAlive()) continue;
            boolean local = firstPerson && player == client.player;
            var avatar = state.playerRenderState;
            hands = local && avatar.hasPlayer ? avatar.firstPersonHandsAndItems : hands;
            boolean animated = local && hands != null && hands.handRenderSelection != null;
            var a = items.source(animated ? hands.mainHandItem : player.getMainHandItem());
            var b = items.source(animated ? hands.offHandItem : player.getOffhandItem());
            if (a == null && b == null) continue;
            Vec3 origin = local ? eye : player.getEyePosition(tick);
            if (local) {
                if (animated && avatar.avatarRenderState != null) {
                    if (prepared==null) {
                        // Packs requesting only lights have no early view-model frame.
                        PoseStack pose = new PoseStack();
                        pose.mulPose(camera.viewRotationMatrix.invert(new Matrix4f()));
                        probe = new SubmitNodeStorage();
                        try {
                            renderer.firstPersonHandsAndItemsRenderer.submitHandsWithItems(
                                    camera.cameraEntityPartialTicks, pose, probe, avatar, hands);
                        } finally {
                            probe = null;
                        }
                    }
                    view.clear();
                    viewLamp(main, a);
                    viewLamp(off, b);
                    view.flip();
                }
            }
            var arm = player.getMainArm();
            if (a != null) place(player, arm, origin, eye, local, main, a, tick);
            if (b != null) place(player, arm.getOpposite(), origin, eye, local, off, b, tick);
        }
        if (!world.grid.equals(grid)) {
            grid = world.grid;
            tiles = new IntArrayList[grid.pages()*8];
        }
        var bytes = encode(new Vec3(world.minX(), world.minY(), world.minZ()));
        var reuse = previous;
        previous = current;
        current = reuse;
        current.clear();
        return bytes;
    }

    private void place(Player player, HumanoidArm arm, Vec3 origin, Vec3 eye, boolean local, Vec3 hand,
                       ItemLights.Source source, float tick) {
        long id = key(player.getId(), arm);
        var relative = local ? hand : poses.get(id);
        Vec3 forward = Vec3.directionFromRotation(0, player.getViewYRot(tick));
        Vec3 side = new Vec3(-forward.z, 0, forward.x);
        Vec3 rest = forward.scale(.5).add(side.scale(arm == HumanoidArm.RIGHT ? .34 : -.34)).add(0, -.37, 0);
        Vec3 delta = relative == null ? rest : eye.add(relative).subtract(origin);
        // HUD perspective exaggerates moves. Keep the side of the carrier
        // stable, while preserving the animated swing and equip motion.
        if (local) delta = rest.lerp(delta, .55);
        if (!Double.isFinite(delta.lengthSqr())) delta = rest;
        Vec3 position = constrain(player, origin, delta, source.radius());
        current.put(id, new Lamp(position, source));
    }

    private Vec3 constrain(Player player, Vec3 origin, Vec3 delta, float radius) {
        double distance = delta.length();
        if (distance == 0) return origin;
        Vec3 end = origin.add(delta);
        var swept = new AABB(origin, end).inflate(radius);
        for (var shape : level.getBlockCollisions(player, swept)) {
            for (var part : shape.toAabbs()) {
                AABB box = part.inflate(radius);
                if (box.contains(origin)) return origin;
                var hit = box.clip(origin, end);
                if (hit.isPresent()) distance = Math.min(distance, origin.distanceTo(hit.get()));
            }
        }
        return origin.add(delta.normalize().scale(distance));
    }

    // One prefix per 8 m tile, plus an end sentinel. Removed lamps survive only as a TAA mask.
    private ByteBuffer encode(Vec3 base) {
        if (current.isEmpty() && previous.isEmpty()) return data.clear().limit(0);
        int header = (tiles.length + 1) * 4;
        int capacity = header + (current.size() + previous.size()) * 48;
        grow(capacity);
        data.clear().position(header);
        for (var e : current.long2ObjectEntrySet()) write(base, e.getValue(), previous.get(e.getLongKey()));
        for (var e : previous.long2ObjectEntrySet())
            if (!current.containsKey(e.getLongKey())) write(base, null, e.getValue());
        int total = data.position();
        for (var tile : tiles) if (tile != null) total += tile.size() * 4;
        if (total == header) return data.clear().limit(0);
        grow(total);
        for (int i = 0; i < tiles.length; i++) {
            data.putInt(i * 4, data.position() / 4);
            if (tiles[i] == null) continue;
            for (int j = 0; j < tiles[i].size(); j++) data.putInt(tiles[i].getInt(j));
            tiles[i].clear();
        }
        data.putInt(tiles.length * 4, data.position() / 4);
        return data.flip();
    }

    private void grow(int size) {
        if (size > data.capacity()) {
            var next = ByteBuffer.allocateDirect(Math.max(size, data.capacity()*2)).order(ByteOrder.nativeOrder());
            next.put(data.flip());
            data = next;
        }
    }

    private void write(Vec3 base, Lamp lamp, Lamp old) {
        var source = (lamp == null ? old : lamp).source;
        Vec3 p = (lamp == null ? old : lamp).position.subtract(base);
        Vec3 q = old == null ? p : old.position.subtract(base);
        boolean changed = lamp == null || old == null || !source.equals(old.source);
        int offset = data.position() / 4;
        boolean relevant = bin(p, offset);
        if (!p.equals(q)) relevant |= bin(q, offset);
        if (!relevant) return;
        put(p, lamp == null ? 0 : source.level()/15f);
        color(data, source);
        put(q, changed ? -1f : (float)p.distanceTo(q));
    }

    private void put(Vec3 p, float w) {
        data.putFloat((float)p.x).putFloat((float)p.y).putFloat((float)p.z).putFloat(w);
    }

    private boolean bin(Vec3 p, int offset) {
        // Maximum support of lampIntensity in emission.glsl.
        int x0 = Math.max(0, (int)Math.floor((p.x-14)/8)), x1 = Math.min(2*grid.x()-1, (int)Math.floor((p.x+14)/8));
        int y0 = Math.max(0, (int)Math.floor((p.y-14)/8)), y1 = Math.min(2*grid.y()-1, (int)Math.floor((p.y+14)/8));
        int z0 = Math.max(0, (int)Math.floor((p.z-14)/8)), z1 = Math.min(2*grid.z()-1, (int)Math.floor((p.z+14)/8));
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            int tile = x + 2*grid.x() * (z + 2*grid.z() * y);
            if (tiles[tile] == null) tiles[tile] = new IntArrayList();
            var list = tiles[tile];
            if (list.isEmpty() || list.getInt(list.size()-1) != offset) list.add(offset);
        }
        return x0<=x1 && y0<=y1 && z0<=z1;
    }
}
