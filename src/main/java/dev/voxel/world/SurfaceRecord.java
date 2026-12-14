package dev.voxel.world;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/** A bounded exterior shell. No vertex buffers, atlas addresses or live game objects on disk. */
record SurfaceRecord(String[] names, int[] cells, short[] ids, int weight) {
    static final SurfaceRecord EMPTY = new SurfaceRecord(new String[0], new int[0], new short[0], 96);
    private static final int DEPTH = 24, MAX_CELLS = 256 * (DEPTH + 4), MAX_NAMES = 1024;
    private static final int MAGIC = 0x53524631; // SRF1

    static final class Builder {
        private final LinkedHashMap<String, Integer> dictionary = new LinkedHashMap<>();
        private int[] cells = new int[2048];
        private short[] ids = new short[2048];
        private int cursor, count, bytes;

        SurfaceRecord advance(DistantModels src, DistantChunk columns, long deadline) {
            for (; cursor < 256; cursor++) {
                if ((cursor & 7) == 0 && System.nanoTime() >= deadline) return null;
                int i = cursor, x = i & 15, z = i >> 4;
                int surface = columns.words[2*i];
                if (DistantColumns.kind(surface) == DistantColumns.WATER) continue;
                int top = src.top(x,z);
                int cap = DistantColumns.kind(surface) == DistantColumns.EMPTY ? top
                        : Math.ceilDiv((short)surface,9)-1;
                int low = Math.max(src.minY(),cap-DEPTH+1);
                if (top > 2047 || low < -2048 || top > cap+4) return EMPTY;
                int sky = 15;
                for (int y = top; y >= low; --y) {
                    BlockState s = src.state(x,y,z);
                    if (s.isAir()) continue;
                    // Fluids retain their column intersection and optical path, even through foliage.
                    int type = src.sample(x,y,z) >> 4;
                    if (type == DistantColumns.WATER || type == DistantSurface.LAVA) break;
                    boolean solid = s.isSolidRender();
                    int mask = 0;
                    if (y == src.minY() || open(s,src.state(x,y-1,z))) mask |= 1;
                    if (y == top || open(s,src.state(x,y+1,z))) mask |= 2;
                    // Unknown neighbours are open. Retain boundary faces so an adjacent
                    // chunk load, removal or edit cannot leave a crack in this chunk.
                    if (z == 0 || open(s,src.state(x,y,z-1))) mask |= 4;
                    if (z == 15 || open(s,src.state(x,y,z+1))) mask |= 8;
                    if (x == 0 || open(s,src.state(x-1,y,z))) mask |= 16;
                    if (x == 15 || open(s,src.state(x+1,y,z))) mask |= 32;
                    if (mask != 0 || !solid) {
                        String name = src.surfaceName(s,x,y,z);
                        Integer id = dictionary.get(name);
                        if (id == null) {
                            id = dictionary.size();
                            bytes += 80 + 2*name.length();
                            if (id >= MAX_NAMES || bytes > 128*1024) return EMPTY;
                            dictionary.put(name,id);
                        }
                        if (count == cells.length) {
                            cells = Arrays.copyOf(cells,count*2);
                            ids = Arrays.copyOf(ids,count*2);
                        }
                        cells[count] = i | (y & 4095) << 8 | sky << 20 | mask << 24;
                        ids[count++] = id.shortValue();
                    }
                    if (solid) sky = 0;
                    else if (s.getBlock() instanceof LeavesBlock) sky = Math.max(0,sky-3);
                }
            }
            if (count == 0) return EMPTY;
            return new SurfaceRecord(dictionary.keySet().toArray(String[]::new),
                    Arrays.copyOf(cells,count),Arrays.copyOf(ids,count),96+bytes+count*6);
        }

        private static boolean open(BlockState s, BlockState other) {
            return !other.isSolidRender() && !(s == other && (s.is(Blocks.GLASS) || s.is(Blocks.TINTED_GLASS)));
        }
    }

    void write(ByteBuffer raw) throws IOException {
        raw.putInt(MAGIC).putShort((short)names.length).putShort((short)cells.length);
        for (String name : names) {
            byte[] utf = name.getBytes(StandardCharsets.UTF_8);
            if (utf.length > 1024 || raw.remaining() < 2 + utf.length + cells.length*6)
                throw new IOException("Over-budget surface palette");
            raw.putShort((short)utf.length).put(utf);
        }
        for (int word : cells) raw.putInt(word);
        for (short id : ids) raw.putShort(id);
    }

    static SurfaceRecord read(ByteBuffer raw) throws IOException {
        if (raw.remaining() < 8 || raw.getInt() != MAGIC) throw new IOException("Invalid surface frame");
        int size = Short.toUnsignedInt(raw.getShort()), count = Short.toUnsignedInt(raw.getShort());
        if (size > MAX_NAMES || count > MAX_CELLS) throw new IOException("Oversized surface frame");
        String[] names = new String[size];
        int bytes = 96+count*6;
        for (int i = 0; i < size; i++) {
            if (raw.remaining() < 2) throw new IOException("Truncated surface palette");
            int len = Short.toUnsignedInt(raw.getShort());
            if (len == 0 || len > 1024 || raw.remaining() < len) throw new IOException("Bad surface name");
            names[i] = new String(raw.array(),raw.position(),len,StandardCharsets.UTF_8);
            bytes += 80+2*names[i].length();
            raw.position(raw.position()+len);
        }
        if (raw.remaining() != 6*count || bytes > 192*1024) throw new IOException("Invalid surface cells");
        int[] cells = new int[count];
        short[] ids = new short[count];
        for (int i = 0; i < count; ++i) cells[i] = raw.getInt();
        for (int i = 0; i < count; ++i) {
            ids[i] = raw.getShort();
            if (Short.toUnsignedInt(ids[i]) >= size) throw new IOException("Bad surface id");
        }
        return new SurfaceRecord(names,cells,ids,bytes);
    }
}
