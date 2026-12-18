package dev.kavora.shaders.world;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

/** Classification used only by the compressed terrain / instance codec. */
final class TerrainClass {
    static final int AIR = 1, SOLID = 2, WATER = 3, LEAVES = 4, GLASS = 5, PARTIAL = 6, THIN = 7;

    static int kind(BlockState state) {
        var block = state.getBlock();
        if (block==Blocks.WATER) return WATER;
        if (block instanceof LeavesBlock) return LEAVES;
        if (block==Blocks.GLASS || block==Blocks.GLASS_PANE || block==Blocks.TINTED_GLASS
                || block instanceof StainedGlassBlock || block instanceof StainedGlassPaneBlock) return GLASS;
        if (block==Blocks.LAVA || state.isSolidRender()) return SOLID;
        int kind = state.getRenderShape()==RenderShape.INVISIBLE ? AIR : coverage(state);
        if (state.getLightEmission()!=0) return kind==AIR ? THIN : kind;
        if ((kind==THIN || kind==AIR) && state.getFluidState().getType().isSame(Fluids.WATER)) return WATER;
        return kind;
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
