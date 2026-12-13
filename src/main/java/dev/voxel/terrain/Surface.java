package dev.voxel.terrain;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

import java.util.IdentityHashMap;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The five high material bits are free in Sodium 0.9.2's compact vertex. The
 * lower three remain intact for the original renderer. Each worker owns a table.
 */
public final class Surface {
    private final IdentityHashMap<BlockState, Integer> bits = new IdentityHashMap<>();

    public int bits(BlockState state) {
        Integer entry = bits.get(state);
        if (entry == null) {
            entry = classify(state) << 3;
            bits.put(state, entry);
        }
        return entry;
    }

    private static int classify(BlockState state) {
        Block b = state.getBlock();
        if (b instanceof LeavesBlock) return 2;
        if (b == GRASS_BLOCK || b == PODZOL || b == MYCELIUM) return 3;
        if (b instanceof StainedGlassBlock || b instanceof StainedGlassPaneBlock || b == TINTED_GLASS) return 4;
        if (b == GLASS || b == GLASS_PANE) return 5;
        if (b instanceof IceBlock || b == PACKED_ICE || b == BLUE_ICE) return 6;
        if (b == SNOW || b == SNOW_BLOCK || b == POWDER_SNOW) return 7;
        if (b == SAND || b == RED_SAND || b == SANDSTONE || b == RED_SANDSTONE) return 8;
        if (state.getLightEmission() > 0) return 9;
        if (b instanceof VegetationBlock || b instanceof VineBlock || b instanceof GrowingPlantBlock) return 10;
        String path = BuiltInRegistries.BLOCK.getKey(b).getPath();
        if (path.startsWith("polished_") || b == OBSIDIAN || b == SMOOTH_QUARTZ) return 11;
        if (b == IRON_BLOCK || b == GOLD_BLOCK || b == NETHERITE_BLOCK || path.contains("copper")) return 12;
        if (path.contains("_planks") || path.contains("_log") || path.endsWith("_wood")) return 13;
        return 1;
    }
}
