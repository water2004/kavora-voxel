package dev.voxel.world;

import dev.voxel.vk.WorldGrid;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.BitSet;
import java.util.function.BiConsumer;

/**
 * One 16-bit sample per resident XZ column, independent of the clip's vertical span.
 * The two high bits identify rain/snow at the receiving surface. A roof hundreds
 * of metres above the eye can still shelter a floor in the local volume.
 */
final class RainColumns {
    static int bytes(WorldGrid grid) { return grid.columns()*256*2; }

    private final WorldGrid grid;
    private final ByteBuffer data;
    private final LevelChunk[] owners;
    private final BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
    private final BitSet dirty = new BitSet(), pending = new BitSet();

    RainColumns(WorldGrid grid) {
        this.grid = grid;
        data = ByteBuffer.allocateDirect(bytes(grid)).order(ByteOrder.nativeOrder());
        owners = new LevelChunk[grid.columns()];
        dirty.set(0,grid.columns());
        pending.set(0,grid.columns());
    }

    void invalidate(int x, int z) {
        dirty.set(grid.slot(x,0,z));
    }

    void update(ClientLevel level, int cx, int cz, LevelChunk chunk, boolean raining) {
        int page = grid.slot(cx,0,cz);
        if (owners[page] != chunk) {
            owners[page] = chunk;
            dirty.set(page);
        }
        if (!raining || !dirty.get(page)) return;
        dirty.clear(page);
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
        if (changed) pending.set(page);
    }

    void flush(BiConsumer<Integer, ByteBuffer> upload) {
        for (int first=pending.nextSetBit(0); first>=0;) {
            int end=pending.nextClearBit(first);
            upload.accept(first*512, data.slice(first*512,(end-first)*512));
            first=pending.nextSetBit(end);
        }
        pending.clear();
    }
}
