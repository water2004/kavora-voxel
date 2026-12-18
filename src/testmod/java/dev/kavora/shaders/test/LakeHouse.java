package dev.kavora.shaders.test;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import static net.minecraft.world.level.block.Blocks.*;

/** One east-facing cabin serves both the daylight and night controls and the reflection shots. */
final class LakeHouse {
    private static final BlockPos FLOOR = new BlockPos(903, 64, 936);

    static void build(ServerLevel level, Scene scene) {
        // Each support stops at the riverbed. Keep the water and nearby forest intact.
        for (int x : new int[]{-5, 5}) {
            for (int z : new int[]{-7, -3, 3, 7}) {
                for (int y = -1; y >= -18; y--) {
                    var p = FLOOR.offset(x, y, z);
                    if (level.getBlockState(p).isSolidRender()) break;
                    level.setBlock(p, SPRUCE_LOG.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }
        for (int x = -7; x <= 7; x++) {
            for (int z = -8; z <= 8; z++) {
                for (int y = 0; y <= 11; y++) {
                    Block b = material(x, y, z, scene);
                    if (b == null) continue;
                    var p = FLOOR.offset(x, y, z);
                    if (!level.getBlockState(p).is(b)) {
                        level.setBlock(p, b.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
    }

    static boolean ready(Level level, Scene scene) {
        return level.getBlockState(FLOOR.offset(5, 2, 1)).is(STAINED_GLASS.lightBlue())
            && level.getBlockState(FLOOR.offset(-3, 2, 3)).is(material(-3, 2, 3, scene))
            && level.getBlockState(FLOOR.offset(-3, 2, 4)).is(material(-3, 2, 4, scene))
            && level.getBlockState(FLOOR.offset(3, 2, 1)).is(material(3, 2, 1, scene))
            && level.getBlockState(FLOOR.offset(7, 2, 3)).is(material(7, 2, 3, scene));
    }

    // Null preserves natural blocks outside the building. Air carves the interior only.
    private static Block material(int x, int y, int z, Scene scene) {
        int ax = Math.abs(x), az = Math.abs(z);
        boolean exterior = scene == Scene.CABIN || scene == Scene.GLIDE || scene == Scene.RAINDECK
                || scene == Scene.STORM || scene == Scene.RIPPLES || scene == Scene.RAINLIGHT
                || scene == Scene.RAINSHINE || scene == Scene.RAINWALK || scene == Scene.LANTERNS
                || scene == Scene.STILLRAIN || scene == Scene.CLEARDECK || scene == Scene.BOARDS
                || scene == Scene.MOORINGS || scene == Scene.PONTOON || scene == Scene.PIERLIGHT;
        boolean post = az == 3 || az == 7;
        if (y == 0) {
            if (x == -7 && az > 1) return null;
            if (ax < 5 && az < 7) return ax == 4 || az == 6 ? BIRCH_PLANKS : SMOOTH_QUARTZ;
            return ax == 5 && post ? SPRUCE_LOG : SPRUCE_PLANKS;
        }
        if (x == 7 && post) {
            if (y == 1) return SPRUCE_FENCE;
            if (y == 2) return exterior ? LANTERN : AIR;
        }
        if (ax > 6) return null;
        int roof = 10 - az / 2;
        if (x == -3 && z == -4 && y >= roof) return y == 11 ? STONE_BRICK_WALL : STONE_BRICKS;
        if (y == roof) return az % 2 == 0 ? DEEPSLATE_TILES : DEEPSLATE_TILE_SLAB;
        if (y > roof || ax > 5 || az > 7) return null;
        if (y == 6) return DARK_OAK_PLANKS;
        if (y > 6) {
            if (x == 5 && az <= 1 && y == 7) return STAINED_GLASS.orange();
            if (x == 4 && az <= 1 && y == 7 && exterior) return SHROOMLIGHT;
            return ax == 5 ? SPRUCE_PLANKS : AIR;
        }
        if (ax == 5 && post) return STRIPPED_DARK_OAK_LOG;
        if (x == 5) {
            if (y == 1 || y == 5) return SPRUCE_PLANKS;
            if (az == 0 || az > 3) return GLASS;
            return z < 0 ? STAINED_GLASS.orange() : STAINED_GLASS.lightBlue();
        }
        if (x == -5 || az == 7) {
            if (x == -5 && az <= 2 && y <= 3) return BOOKSHELF;
            return y == 5 || az == 7 && ax == 2 ? STRIPPED_SPRUCE_LOG : CALCITE;
        }

        // BAFFLE and APERTURE differ by exactly one voxel. The lamp remains one
        // block behind the screen, which reaches from the floor to the ceiling.
        if (x < 0 && z == 3) {
            if (x == -3 && y == 2 && scene == Scene.APERTURE) return AIR;
            return x == -1 ? STRIPPED_SPRUCE_LOG : SMOOTH_QUARTZ;
        }
        if (x == -3 && z == 4 && y == 2 && scene != Scene.PRISM && scene != Scene.SHELTER) return SHROOMLIGHT;
        // A second, displaced sheet in front of the blue window. The
        // same ray can reach this glass, the exterior glass and the river.
        if (scene == Scene.GLAZE && x == 3 && z == 1 && (y == 2 || y == 3)) {
            return STAINED_GLASS.magenta();
        }
        if (x == 2 && az == 5) {
            if (y == 1) return STRIPPED_SPRUCE_WOOD;
            if (y == 2) return exterior ? LANTERN : POTTED_FERN;
        }
        if (x == -4 && az <= 2 && y == 1) return DARK_OAK_SLAB;
        if (post && y == 5) return DARK_OAK_PLANKS;
        return AIR;
    }
}
