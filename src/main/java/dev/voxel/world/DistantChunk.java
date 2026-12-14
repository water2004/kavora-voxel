package dev.voxel.world;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Immutable after publication. Only strings and primitive data ever reach the storage thread. */
final class DistantChunk {
    static final int MAX_RAW = 256 * 1024;
    // Upper bound for a decoded record, including up to 512 material names.
    static final int MAX_WEIGHT = 2200 + 2 * MAX_RAW + 72 * 512;
    final int[] words;          // Same geometry as DistantColumns, Y = two 16-bit dictionary indices.
    final String[] materials;   // Entry zero means no surface. No transient model IDs or atlas colors.
    final int[] gaps;          // Optional secondary air cuts for complex islands, one word per column.
    final int weight;

    private DistantChunk(int[] words, String[] materials, int[] gaps) {
        this.gaps = gaps;
        this.words = words;
        this.materials = materials;
        int size = 2200 + (gaps == null ? 0 : 1040);
        for (int i = 1; i < materials.length; i++) size += 72 + 2 * materials[i].length();
        weight = size;
    }

    static final class Builder {
        private final LinkedHashMap<String, Integer> dictionary = new LinkedHashMap<>();
        private final int[] words = new int[DistantColumns.WORDS];

        private int[] gaps;

        void cuts(int index, int value) {
            if (value == 0) return;
            if (gaps == null) gaps = new int[256];
            gaps[index] = value;
        }

        private int id(String name) {
            if (name == null) return 0;
            var found = dictionary.get(name);
            if (found != null) return found;
            int next = dictionary.size() + 1;
            dictionary.put(name, next);
            return next;
        }

        void set(int index, int shape, String top, String lower) {
            words[2 * index] = shape;
            words[2 * index + 1] = id(top) | id(lower) << 16;
        }

        void copy(int index, DistantChunk old) {
            if (old.gaps != null) cuts(index, old.gaps[index]);
            int pair = old.words[2 * index + 1];
            set(index, old.words[2 * index], old.materials[pair & 65535], old.materials[pair >>> 16]);
        }

        DistantChunk finish() {
            String[] names = new String[dictionary.size() + 1];
            dictionary.forEach((name, i) -> names[i] = name);
            return new DistantChunk(words, names, gaps);
        }
    }

    /** One bounded codec per archive owner. The zlib frame covers exactly one chunk. */
    static final class Codec implements AutoCloseable {
        static final int MAX_COMPRESSED = 64 * 1024;
        private final ByteBuffer raw = ByteBuffer.allocate(MAX_RAW);
        private final byte[] compressed = new byte[MAX_COMPRESSED];
        private final Deflater compressor = new Deflater(Deflater.BEST_SPEED);
        private final Inflater decoder = new Inflater();

        byte[] encode(DistantChunk chunk) throws IOException {
            raw.clear().putShort((short) (chunk.materials.length - 1));
            for (int i = 1; i < chunk.materials.length; i++) {
                byte[] name = chunk.materials[i].getBytes(StandardCharsets.UTF_8);
                if (name.length > 1024 || name.length + 2 + DistantColumns.WORDS * 4 > raw.remaining()) {
                    throw new IOException("Material dictionary exceeds record budget");
                }
                raw.putShort((short) name.length).put(name);
            }
            // Planar layout lets flat terrain compress without interleaved palette noise.
            for (int j = 0; j <= 1; j++) {
                for (int i = j; i < chunk.words.length; i += 2) raw.putInt(chunk.words[i]);
            }
            if (chunk.gaps != null) {
                if (raw.remaining() < 1024) throw new IOException("No space for column cuts");
                for (int cuts : chunk.gaps) raw.putInt(cuts);
            }
            return compress();
        }

        // Surface payloads depend on exposed geometry, unlike the fixed
        // column layout. Stream them without imposing column record limits.
        byte[] encodeSurface(SurfaceRecord surface) throws IOException {
            compressor.reset();
            var encoded = new java.io.ByteArrayOutputStream();
            try (var out = new java.io.DataOutputStream(new java.util.zip.DeflaterOutputStream(encoded, compressor))) {
                surface.write(out);
            }
            return encoded.toByteArray();
        }

        private byte[] compress() throws IOException {
            compressor.reset();
            compressor.setInput(raw.array(), 0, raw.position());
            compressor.finish();
            int size = compressor.deflate(compressed);
            if (!compressor.finished()) throw new IOException("Compressed column record exceeds 64 KiB");
            return Arrays.copyOf(compressed, size);
        }

        private ByteBuffer inflate(byte[] frame) throws IOException {
            decoder.reset();
            decoder.setInput(frame);
            int len;
            try {
                len = decoder.inflate(raw.array());
            } catch (DataFormatException e) {
                throw new IOException("Invalid terrain frame", e);
            }
            if (!decoder.finished() || decoder.getRemaining() != 0) {
                throw new IOException("Invalid terrain frame size");
            }
            return raw.clear().limit(len);
        }

        SurfaceRecord decodeSurface(byte[] frame) throws IOException {
            decoder.reset();
            try (var in = new java.io.DataInputStream(new java.io.BufferedInputStream(
                    new java.util.zip.InflaterInputStream(new java.io.ByteArrayInputStream(frame),decoder)))) {
                SurfaceRecord result = SurfaceRecord.read(in);
                if (in.read() != -1 || decoder.getBytesRead() != frame.length)
                    throw new IOException("Trailing surface data");
                return result;
            }
        }

        DistantChunk decode(byte[] frame) throws IOException {
            if (inflate(frame).remaining() < 2 + 4 * DistantColumns.WORDS)
                throw new IOException("Truncated terrain record");
            int count = Short.toUnsignedInt(raw.getShort());
            if (count > 512) throw new IOException("Invalid material count");
            String[] names = new String[count + 1];
            for (int i = 1; i <= count; i++) {
                if (raw.remaining() < 2) throw new IOException("Truncated material table");
                int size = Short.toUnsignedInt(raw.getShort());
                if (size == 0 || size > 1024 || size > raw.remaining()) throw new IOException("Bad material name");
                names[i] = new String(raw.array(), raw.position(), size, StandardCharsets.UTF_8);
                raw.position(raw.position() + size);
            }
            int tail = raw.remaining() - DistantColumns.WORDS * 4;
            if (tail != 0 && tail != 1024) throw new IOException("Invalid column count");
            int[] words = new int[DistantColumns.WORDS];
            for (int i = 0; i < words.length; i += 2) words[i] = raw.getInt();
            for (int i = 0; i < words.length; i += 2) {
                int pair = raw.getInt();
                int kind = DistantColumns.kind(words[i]);
                if (kind == DistantColumns.UNKNOWN || (pair & 65535) > count || (pair >>> 16) > count
                        || (kind == DistantColumns.EMPTY ? pair != 0 : (pair & 65535) == 0)) {
                    throw new IOException("Invalid column references");
                }
                words[i + 1] = pair;
            }
            int[] gaps = null;
            if (tail != 0) {
                gaps = new int[256];
                for (int i = 0; i < 256; i++) gaps[i] = raw.getInt();
            }
            return new DistantChunk(words, names, gaps);
        }

        @Override
        public void close() {
            compressor.end();
            decoder.end();
        }
    }
}
