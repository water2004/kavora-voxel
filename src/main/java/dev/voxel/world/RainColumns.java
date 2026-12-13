package dev.voxel.world;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BiConsumer;

/**
 * One 16-bit sample per resident XZ column, independent of the clip's vertical span.
 * The two high bits identify rain/snow at the receiving surface. A roof hundreds
 * of metres above the eye can still shelter a floor in the local volume.
 */
final class RainColumns {
    static final int BYTES = 64 * 256 * 2;
    private static final int OFFSET = VoxelWorld.CELL_BYTES + OpticalPalette.BYTES + EmitterGrid.BYTES;
    private final ByteBuffer data = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private final LevelChunk[] owners = new LevelChunk[64];
    private final BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
    private long dirty = -1L, pending = -1L;

    private static int index(int x, int z) { return (x & 7) + ((z & 7) << 3); }

    void invalidate(int x, int z) {
        dirty |= 1L << index(x, z);
    }

    void update(ClientLevel level, int cx, int cz, LevelChunk chunk, boolean raining) {
        int page = index(cx, cz);
        long bit = 1L << page;
        if (owners[page] != chunk) {
            owners[page] = chunk;
            dirty |= bit;
        }
        if (!raining || (dirty & bit) == 0) return;
        dirty &= ~bit;
        int start = page << 9;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            int packed = 0;
            if (chunk != null) {
                int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
                int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) + 1;
                int kind = switch (level.getPrecipitationAt(sample.set(x, y, z))) {
                    case RAIN -> 1;
                    case SNOW -> 2;
                    default -> 0;
                };
                packed = (y & 0x3fff) | (kind << 14);
            }
            int offset = start + i * 2;
            if (data.getShort(offset) != (short)packed) {
                data.putShort(offset, (short)packed);
                changed = true;
            }
        }
        if (changed) pending |= bit;
    }

    void flush(BiConsumer<Integer, ByteBuffer> upload) {
        while (pending != 0) {
            int first = Long.numberOfTrailingZeros(pending);
            int count = Long.numberOfTrailingZeros(~(pending >>> first));
            upload.accept(OFFSET + first * 512, data.slice(first * 512, count * 512));
            pending &= ~((-1L >>> (64 - count)) << first);
        }
    }
}
