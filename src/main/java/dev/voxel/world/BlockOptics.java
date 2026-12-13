package dev.voxel.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;

import java.util.IdentityHashMap;

/** Secondary-ray proxies. The rasterizer still draws each model with its own textures. */
final class BlockOptics {
    static final int AIR = 1, SOLID = 2, WATER = 3, LEAVES = 4, GLASS = 5, PARTIAL = 6, THIN = 7;
    // Local-only flags sit between the palette index and the mist affinity.
    static final int AREA = 1 << 15;
    static final int SHEETS = 1 << 16;
    final OpticalPalette palette = new OpticalPalette();
    private final IdentityHashMap<BlockState, Integer> cache = new IdentityHashMap<>();

    // A pathological archive can contain many more block states than
    // the active volume. Keep at least three quarters of the IDs available
    // to nearby geometry and use per-column colour for any overflow.
    int distantSlot(BlockState state) {
        if (!palette.hasDistantSpace() && !cache.containsKey(state)) return 0;
        return material(state) & 0x7fff;
    }

    int material(BlockState state) {
        if (state.isAir()) return AIR << 24;
        Integer material = cache.get(state);
        if (material == null) {
            material = palette.append(state, describe(state));
            if (state.is(Blocks.LAVA)) material |= AREA;
            cache.put(state, material);
        }
        return material;
    }

    static int describe(BlockState state) {
        var block = state.getBlock();
        if (block == Blocks.WATER) return pack(WATER, 0x487c98);
        if (block instanceof LeavesBlock) return pack(LEAVES, 0x598044);
        if (block == Blocks.GLASS || block == Blocks.GLASS_PANE) return pack(GLASS, 0xe6f7ff);
        if (block == Blocks.TINTED_GLASS) return pack(GLASS, 0x534760);
        if (block instanceof StainedGlassBlock glass) return pack(GLASS, glass.getColor().getTextureDiffuseColor());
        if (block instanceof StainedGlassPaneBlock pane) return pack(GLASS, pane.getColor().getTextureDiffuseColor());

        var map = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        int rgb = map == MapColor.NONE ? 0x918b84 : map.col;
        int kind;
        if (block == Blocks.LAVA) {
            kind = SOLID;
        } else if (state.getRenderShape() == RenderShape.INVISIBLE) {
            kind = AIR;
        } else if (state.isSolidRender()) {
            kind = SOLID;
        } else {
            kind = coverage(state);
        }

        if (state.getLightEmission() != 0) {
            String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
            rgb = lamp(path, rgb);
            if (kind == AIR) kind = THIN;
        } else if ((kind == THIN || kind == AIR) && state.getFluidState().getType().isSame(Fluids.WATER)) {
            // Seagrass and kelp occupy fluid cells, including the surface of shallow water.
            return pack(WATER, 0x487c98);
        }
        return pack(kind, rgb);
    }

    private static int pack(int kind, int rgb) {
        return kind << 24 | Integer.reverseBytes(rgb) >>> 8;
    }

    /** Linear light tint for common emitters. Light level controls intensity separately. */
    private static int lamp(String path, int fallback) {
        if (path.contains("soul")) return 0x32deff;
        if (path.contains("redstone_torch") || path.contains("redstone_ore")) return 0xff1608;
        if (path.contains("lava") || path.contains("magma")) return 0xff4208;
        if (path.contains("portal") || path.contains("amethyst") || path.contains("anchor")) return 0x9654ff;
        if (path.contains("sea_lantern") || path.contains("end_rod")) return 0xb9eaff;
        if (path.contains("copper") || path.contains("lichen") || path.contains("sculk")) return 0x62f5c8;
        if (path.contains("torch") || path.contains("fire") || path.contains("lantern")
                || path.contains("candle") || path.contains("furnace")) return 0xff7628;
        if (path.contains("glowstone") || path.contains("lamp") || path.contains("shroomlight")) return 0xffad57;
        return fallback;
    }

    /** Octant b = x + 2*z + 4*y. Reserve masks 0..7 for named kinds. */
    private static int coverage(BlockState state) {
        if (state.getBlock().hasDynamicShape()) return PARTIAL;
        var shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (shape.isEmpty()) return THIN;
        int mask = 0;
        for (var box : shape.toAabbs()) {
            for (int i = 0; i < 8; i++) {
                if (box.contains(0.25 + 0.5 * (i & 1), 0.25 + 0.5 * (i >> 2), 0.25 + 0.5 * (i >> 1 & 1))) {
                    mask |= 1 << i;
                }
            }
        }
        if (mask == 255) return SOLID;
        return mask >= 8 ? mask : PARTIAL;
    }
}
