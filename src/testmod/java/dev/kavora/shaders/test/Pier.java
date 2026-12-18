package dev.kavora.shaders.test;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import static net.minecraft.world.level.block.Blocks.*;

/** Matched dry, wet and night views. The portico shelters half the paving. */
final class Pier {
    private static final BlockPos ORIGIN = new BlockPos(-4024, 64, -3656);
    private static final Block[] SAMPLES = {SMOOTH_QUARTZ, IRON_BLOCK, GOLD_BLOCK, COPPER_BLOCK.waxed().unaffected(),
            COPPER_BLOCK.waxed().exposed(), COPPER_BLOCK.waxed().oxidized(), OBSIDIAN};

    static boolean ready(Level level, Scene scene) {
        return level.getBlockState(ORIGIN.offset(-4, 40, 0)).is(scene == Scene.EAVES ? GLASS : AIR)
            && level.getBlockState(ORIGIN.offset(2, 2, -2)).is(GOLD_BLOCK)
            && level.getBlockState(ORIGIN.offset(-9, 6, -5)).is(CUT_COPPER.waxed().oxidized())
            && level.getBlockState(ORIGIN.offset(-6, 0, 6)).is(SPRUCE_PLANKS);
    }

    static void build(ServerLevel level, Scene scene) {
        // This canopy is above all four resident voxel sections.
        Block canopy = scene == Scene.EAVES ? GLASS : AIR;
        for (int x = -6; x <= -2; x++) {
            for (int z = -1; z <= 1; z++) {
                BlockPos p = ORIGIN.offset(x, 40, z);
                if (!level.getBlockState(p).is(canopy))
                    level.setBlock(p, canopy.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
        for (int x = -12; x <= 9; x++) {
            for (int z = -10; z <= 10; z++) {
                for (int y = -1; y <= 6; y++) {
                    Block block = material(x, y, z);
                    BlockPos p = ORIGIN.offset(x, y, z);
                    if (!level.getBlockState(p).is(block))
                        level.setBlock(p, block.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    private static Block material(int x, int y, int z) {
        int a = Math.abs(z);
        boolean bay = (x+10)%6 == 0;
        if (y < 0) return DEEPSLATE_BRICKS;
        if (a == 10 || x == 9 || x == -12) {
            if (y == 0) return DARK_OAK_PLANKS;
            if ((bay && a == 10) || (z % 5 == 0 && a != 10)) {
                if (y == 1) return STONE_BRICK_WALL;
                if (y == 2) return LANTERN;
            }
            return AIR;
        }
        if (y == 0) {
            if (x == 2 || x == -11 || a == 8) return POLISHED_BLACKSTONE;
            if (x > 2 || a >= 6) return SPRUCE_PLANKS;
            if (z == -5 || z == 5) return DEEPSLATE_BRICKS;
            if (a <= 1) return POLISHED_ANDESITE;
            return SMOOTH_STONE;
        }
        if (x == 2 && a <= 6 && z % 2 == 0) {
            if (y <= 2) return SAMPLES[3+z/2];
            if (y == 3 && a == 6) return LANTERN;
        }
        if (x == 5 && a <= 6 && a % 4 == 0) {
            if (y == 1) return BRICKS;
            if (y == 2) return SOUL_LANTERN;
        }
        if (x >= -11 && x <= 3 && z <= -3) {
            if (y == 6) return CUT_COPPER.waxed().oxidized();
            if (y == 5 && (bay || z == -3 || z == -9)) return DARK_OAK_PLANKS;
            if (bay && (z == -4 || z == -8)) {
                if (x < 2 || z == -8) return y == 1 ? DEEPSLATE_BRICKS : STRIPPED_SPRUCE_LOG;
            }
            if (z == -6 && x == -4 && y == 4)
                return SHROOMLIGHT;
        }
        return AIR;
    }
}
