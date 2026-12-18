package dev.kavora.shaders.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.IdentityHashMap;
import net.minecraft.world.level.block.Block;
import static dev.kavora.shaders.world.TerrainSection.*;
import net.minecraft.core.Registry;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.world.level.EmptyBlockGetter;
import java.io.*;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.zip.*;
import net.minecraft.world.level.chunk.LevelChunkSection;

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

    // Captured on the client thread. A null entry represents an air section.
    record Source(LevelChunkSection[] sections, BitSet edits) {
        static Source copy(LevelChunkSection[] live, BitSet edits) {
            var sections=new LevelChunkSection[live.length];
            for (int i=0;i<live.length;i++) if (!live[i].hasOnlyAir()) sections[i]=live[i].copy();
            return new Source(sections,edits);
        }
    }

    /** Worker-owned state. Never touches the client level, atlas or baked models. */
    static final class Capture {
        private final int base;
        private final LinkedHashMap<String,Integer> dictionary=new LinkedHashMap<>();
        private final TerrainSection.Builder builder=new TerrainSection.Builder();
        private final Registry<Biome> biomes;
        private final IdentityHashMap<BlockState, Integer> shapes = new IdentityHashMap<>();
        private final Long2ObjectLinkedOpenHashMap<String> names = new Long2ObjectLinkedOpenHashMap<>();

        Capture(int base,Registry<Biome> biomes) {
            this.base=base;
            this.biomes=biomes;
        }

        int flags(BlockState state) {
            return shapes.computeIfAbsent(state, s -> classify(s) | (s.isSolidRender() ? OPAQUE : 0)
                    | (s.is(Blocks.WATER) || s.is(Blocks.LAVA) ? FLUID : 0));
        }

        private static int classify(BlockState state) {
            int kind = TerrainClass.kind(state);
            if (kind == WATER || state.is(Blocks.LAVA)) {
                return (kind == WATER ? WATER : EMISSIVE) << 4
                        | Math.clamp(Math.round(state.getFluidState().getOwnHeight() * 9), 1, 9);
            }
            if (state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW)) return SOLID << 4 | 9;
            if (state.getLightEmission() >= 8) return EMISSIVE << 4 | 9;
            if (kind == TerrainClass.AIR) return 0;
            if (state.is(Blocks.SNOW) || kind >= 8) kind = PARTIAL;
            if (kind == TerrainClass.THIN) return 0;
            int height = 9;
            if (kind == PARTIAL && !state.getBlock().hasDynamicShape()) {
                var shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                if (!shape.isEmpty()) height = Math.clamp(Math.round(shape.max(Direction.Axis.Y) * 9), 1, 9);
            }
            return kind << 4 | height;
        }

        String surfaceName(BlockState state, Biome biome) {
            long code = DistantStore.key(Block.getId(state), biomes.getId(biome));
            String key = names.getAndMoveToLast(code);
            if (key != null) return key;
            key = BlockStateParser.serialize(state) + " " + biomes.getKey(biome);
            if (names.size() >= 8192) names.removeFirst();
            names.put(code, key);
            return key;
        }

        DistantChunk build(Source column,DistantChunk previous) {
            var sourceSections=column.sections();
            var sections=new TerrainSection[sourceSections.length];
            for (int cursor=0;cursor<sections.length;cursor++) {
                if (previous!=null && column.edits()!=null && !column.edits().get(cursor)) {
                    sections[cursor]=previous.sections[cursor];
                    continue;
                }
                var source=sourceSections[cursor];
                if (source==null || source.hasOnlyAir()) continue;
                for (int cell=0; cell<4096; cell++) {
                    int x=cell&15, z=(cell>>4)&15, y=cell>>8;
                    var state=source.getBlockState(x,y,z);
                    if (state.isAir()) {
                        builder.cells[cell]=0;
                        continue;
                    }
                    String name=surfaceName(state,source.getNoiseBiome(x>>2,y>>2,z>>2).value());
                    Integer id=dictionary.get(name);
                    if (id==null) {
                        id=dictionary.size()+1;
                        builder.flags[id]=flags(state);
                        dictionary.put(name,id);
                    }
                    builder.cells[cell]=id;
                }
                if (!dictionary.isEmpty()) {
                    String[] names=new String[dictionary.size()+1];
                    dictionary.forEach((name,i)->names[i]=name);
                    sections[cursor]=builder.build(names);
                }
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
