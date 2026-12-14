package dev.voxel.world;

import java.io.*;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.zip.*;
import net.minecraft.world.level.chunk.LevelChunk;

/** The disk, mesh and ray paths share exactly one snapshot, without atlas indices. */
final class DistantChunk {
    final int minSection;
    final TerrainSection[] sections;
    final int weight;
    DistantChunk(int minSection,TerrainSection[] sections) {
        this.minSection=minSection;
        this.sections=sections;
        int bytes=56+8*sections.length;
        for (var s : sections) if (s!=null) bytes+=s.weight;
        weight=bytes;
    }

    static final class Capture {
        private final DistantChunk previous;
        private final BitSet edits;
        private final LinkedHashMap<String,Integer> dictionary=new LinkedHashMap<>();
        private final TerrainSection.Builder builder=new TerrainSection.Builder();
        private TerrainSection[] sections;
        private int cursor, cell;

        Capture(DistantChunk previous, BitSet edits) {
            this.previous=previous;
            this.edits=edits;
        }

        // Resume at a horizontal slice boundary. The caller invalidates a
        // partial capture if another packet modifies the same chunk.
        DistantChunk advance(LevelChunk chunk,DistantModels models,long deadline) {
            int base=chunk.getMinY()>>4;
            if (sections==null) sections=new TerrainSection[chunk.getSections().length];
            for (; cursor<sections.length; cursor++) {
                if (previous!=null && !edits.get(cursor)) {
                    sections[cursor]=previous.sections[cursor];
                    continue;
                }
                var source=chunk.getSection(cursor);
                if (source.hasOnlyAir()) continue;
                for (; cell<4096; cell++) {
                    if ((cell&255)==0 && System.nanoTime()>=deadline) return null;
                    int x=cell&15, z=(cell>>4)&15, y=cell>>8;
                    var state=source.getBlockState(x,y,z);
                    if (state.isAir()) {
                        builder.cells[cell]=0;
                        continue;
                    }
                    String name=models.surfaceName(state,x,(base+cursor)*16+y,z);
                    Integer id=dictionary.get(name);
                    if (id==null) {
                        id=dictionary.size()+1;
                        builder.flags[id]=models.flags(state);
                        dictionary.put(name,id);
                    }
                    builder.cells[cell]=id;
                }
                if (!dictionary.isEmpty()) {
                    String[] names=new String[dictionary.size()+1];
                    dictionary.forEach((name,i)->names[i]=name);
                    sections[cursor]=builder.build(names);
                }
                cell=0;
                dictionary.clear();
            }
            return new DistantChunk(base,sections);
        }
    }

    static final class Codec implements AutoCloseable {
        private final Deflater compressor=new Deflater(Deflater.BEST_SPEED);
        private final Inflater decoder=new Inflater();

        byte[] encode(DistantChunk chunk) throws IOException {
            compressor.reset();
            var bytes=new ByteArrayOutputStream();
            try (var out=new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(bytes,compressor)))) {
                out.writeInt(chunk.minSection);
                out.writeShort(chunk.sections.length);
                for (var s : chunk.sections) {
                    out.writeBoolean(s!=null);
                    if (s!=null) s.write(out);
                }
            }
            return bytes.toByteArray();
        }

        DistantChunk decode(byte[] frame) throws IOException {
            decoder.reset();
            var bytes=new ByteArrayInputStream(frame);
            try (var in=new DataInputStream(new BufferedInputStream(new InflaterInputStream(bytes,decoder)))) {
                int base=in.readInt(), n=in.readUnsignedShort();
                // Minecraft's packed BlockPos has 12 signed Y bits.
                if (base< -128 || base>=128 || n==0 || n>128-base) throw new IOException("Bad section range");
                var sections=new TerrainSection[n];
                for (int i=0; i<n; i++) if (in.readBoolean()) sections[i]=TerrainSection.read(in);
                if (in.read()!=-1 || !decoder.finished() || decoder.getBytesRead()!=frame.length)
                    throw new IOException("Invalid terrain frame length");
                return new DistantChunk(base,sections);
            }
        }

        @Override public void close() {
            compressor.end();
            decoder.end();
        }
    }
}
