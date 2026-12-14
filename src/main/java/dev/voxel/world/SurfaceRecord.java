package dev.voxel.world;

import java.io.IOException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/** A bounded exterior shell. No vertex buffers, atlas addresses or live game objects on disk. */
record SurfaceRecord(String[] names, int[] cells, short[] ids, int weight) {
    static final SurfaceRecord EMPTY = new SurfaceRecord(new String[0], new int[0], new short[0], 96);
    private static final int MAGIC = 0x53524632; // SRF2
    // Follow the lowest observed supporting surface, including terrain
    // below roofs and foliage. Complete its section, irrespective of height.
    static int floor(int[] columns) {
        int bottom = Integer.MAX_VALUE;
        for (int i=0; i<columns.length; i+=2) {
            int v = columns[i], kind = DistantColumns.kind(v);
            if (kind<=DistantColumns.EMPTY || kind==DistantColumns.WATER) continue;
            int top = Math.ceilDiv((short)v,9), drop = DistantColumns.drop(v);
            int support = drop==DistantColumns.VOID ? top-DistantColumns.thickness(v) : top-drop-1;
            bottom = Math.min(bottom,support);
        }
        return bottom==Integer.MAX_VALUE ? Short.MIN_VALUE : (bottom>>4)<<4;
    }

    static final class Builder {
        private final LinkedHashMap<String, Integer> dictionary = new LinkedHashMap<>();
        private int[] cells = new int[2048];
        private short[] ids = new short[2048];
        private int cursor, count, bytes, low;

        SurfaceRecord advance(DistantModels src, DistantChunk columns, long deadline) {
            if (cursor==0) low = Math.max(src.minY(),floor(columns.words));
            for (; cursor < 256; cursor++) {
                if ((cursor & 7) == 0 && System.nanoTime() >= deadline) return null;
                int i = cursor, x = i & 15, z = i >> 4;
                int surface = columns.words[2*i];
                if (DistantColumns.kind(surface) == DistantColumns.WATER) continue;
                int top = src.top(x,z);
                // Signed 12-bit block Y matches Minecraft's packed position.
                if (top > 2047 || low < -2048) return EMPTY;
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
                            if (id > 0xffff) return EMPTY; // unsigned short record index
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

    void write(DataOutputStream out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(names.length);
        out.writeInt(cells.length);
        for (String name : names) {
            byte[] utf = name.getBytes(StandardCharsets.UTF_8);
            if (utf.length > 0xffff) throw new IOException("Surface name exceeds u16 length");
            out.writeShort(utf.length);
            out.write(utf);
        }
        for (int word : cells) out.writeInt(word);
        for (short id : ids) out.writeShort(id);
    }

    static SurfaceRecord read(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("Invalid surface frame");
        int size = in.readInt(), count = in.readInt();
        // A chunk has 16x16 columns and a signed 12-bit Y.
        if (size<0 || size>count || size>0x10000 || count>16*16*4096)
            throw new IOException("Invalid surface frame lengths");
        String[] names = new String[size];
        int bytes = 96+count*6;
        for (int i = 0; i < size; i++) {
            int len = in.readUnsignedShort();
            if (len == 0) throw new IOException("Bad surface name");
            byte[] utf = new byte[len];
            in.readFully(utf);
            names[i] = new String(utf,StandardCharsets.UTF_8);
            bytes += 80+2*names[i].length();
        }
        int[] cells = new int[count];
        short[] ids = new short[count];
        for (int i = 0; i < count; ++i) cells[i] = in.readInt();
        for (int i = 0; i < count; ++i) {
            ids[i] = in.readShort();
            if (Short.toUnsignedInt(ids[i]) >= size) throw new IOException("Bad surface id");
        }
        return new SurfaceRecord(names,cells,ids,bytes);
    }
}
