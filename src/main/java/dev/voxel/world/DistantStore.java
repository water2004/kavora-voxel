package dev.voxel.world;

import java.io.*;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.CRC32C;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

/** Only the archive worker performs disk access. Regions group 16x16 observed chunks. */
final class DistantStore implements AutoCloseable {
    private static final int MAGIC = 0x56444331; // VDC1
    private static final int MAX_CACHE = 24 << 20;
    private final LinkedHashMap<Long, Region> cache = new LinkedHashMap<>(64, .75f, true);
    private final Path directory;
    private final FileChannel owner;
    private final FileLock lock;
    private final DistantChunk.Codec codec;
    private int bytes;
    private long nextOpen, nextWrite;
    long hits, writes, opened, saved, rejected;

    static Path directory(Path game, String world, long seed, String dimension, int minY, int height) {
        return game.resolve("voxelrenderer/columns-v1")
                .resolve(digest(world + '\0' + seed))
                .resolve(digest(dimension + '\0' + minY + '\0' + height));
    }

    private static String digest(String scope) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static long key(int x, int z) { return (x & 0xffffffffL) | (long) z << 32; }
    static int x(long k) { return (int) k; }
    static int z(long k) { return (int) (k >> 32); }
    static long region(long k) { return key(x(k) >> 4, z(k) >> 4); }
    static int slot(long k) { return (x(k) & 15) | (z(k) & 15) << 4; }
    static long chunk(long region, int i) { return key(x(region) * 16 + (i & 15), z(region) * 16 + (i >> 4)); }

    DistantStore(Path directory) throws IOException {
        this.directory = Files.createDirectories(directory);
        owner = FileChannel.open(directory.resolve("writer.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = owner.tryLock();
            if (lock == null) throw new IOException("Distant terrain archive already open");
            codec = new DistantChunk.Codec();
        } catch (IOException | RuntimeException error) {
            owner.close();
            throw error;
        }
    }

    private static final class Region {
        final byte[][] entries = new byte[256][];
        int weight = 2304;
        long dirtyAt;
        void set(int slot, byte[] data) {
            if (entries[slot] != null) weight -= entries[slot].length + 24;
            if (data != null) weight += data.length + 24;
            entries[slot] = data;
        }
    }

    DistantChunk get(long k) throws IOException {
        Region region = load(region(k));
        byte[] frame = region.entries[slot(k)];
        if (frame == null) return null;
        try {
            DistantChunk decoded = codec.decode(frame);
            hits++;
            return decoded;
        } catch (IOException malformed) {
            rejected++;
            replace(region, slot(k), null);
            return null;
        }
    }

    SurfaceRecord getSurface(long k) throws IOException {
        Region region = load(region(k));
        byte[] frame = region.entries[slot(k)];
        if (frame == null) return SurfaceRecord.EMPTY;
        try {
            return codec.decodeSurface(frame);
        } catch (IOException malformed) {
            rejected++;
            replace(region, slot(k), null);
            return SurfaceRecord.EMPTY;
        }
    }

    void putSurface(long k, SurfaceRecord surface) throws IOException {
        byte[] next = null;
        if (surface != SurfaceRecord.EMPTY) {
            try {
                next = codec.encodeSurface(surface);
            } catch (IOException overBudget) {
                rejected++;
            }
        }
        update(load(region(k)), k, next);
    }

    void put(long k, DistantChunk chunk) throws IOException {
        Region region = load(region(k));
        byte[] next;
        try {
            next = codec.encode(chunk);
        } catch (IOException overBudget) {
            rejected++;
            next = null; // Don't indefinitely replay a stale predecessor.
        }
        update(region, k, next);
    }

    private void update(Region region, long k, byte[] next) throws IOException {
        if (Arrays.equals(region.entries[slot(k)], next)) return;
        replace(region, slot(k), next);
        writes++;
        trim();
    }

    private void replace(Region region, int slot, byte[] data) {
        bytes -= region.weight;
        region.set(slot, data);
        bytes += region.weight;
        if (region.dirtyAt == 0) region.dirtyAt = System.nanoTime();
    }

    private Path path(long id) {
        return directory.resolve("r." + x(id) + "." + z(id) + ".vdc");
    }

    private Region load(long id) throws IOException {
        Region region = cache.get(id);
        if (region != null) return region;
        // Negative lookups are cached too, so a 3 km view needs only ~600 file probes.
        LockSupport.parkNanos(nextOpen - System.nanoTime());
        nextOpen = System.nanoTime() + 2_000_000L;
        opened++;
        try {
            region = read(id);
        } catch (NoSuchFileException absent) {
            region = new Region();
        } catch (EOFException | StreamCorruptedException malformed) {
            rejected++;
            region = new Region();
        }
        cache.put(id, region);
        bytes += region.weight;
        trim();
        return region;
    }

    private void trim() throws IOException {
        while (cache.size() > 768 || (cache.size()>1 && bytes > MAX_CACHE)) {
            var victim = cache.firstEntry();
            if (victim.getValue().dirtyAt != 0) flush(victim.getKey(), victim.getValue(), false);
            cache.pollFirstEntry();
            bytes -= victim.getValue().weight;
        }
    }

    void flushDue() throws IOException {
        long now = System.nanoTime();
        if (now < nextWrite) return;
        for (var entry : cache.entrySet()) {
            long since = entry.getValue().dirtyAt;
            if (since != 0 && now - since > 500_000_000L) {
                flush(entry.getKey(), entry.getValue(), false);
                return;
            }
        }
    }

    private static int crc(byte[] data) {
        CRC32C checksum = new CRC32C();
        checksum.update(data);
        return (int) checksum.getValue();
    }

    // Big endian: magic, rx, rz, count, sorted (u8 slot, i32 length, crc32c),
    // header crc32c, then independently compressed native chunks in slot order.
    private Region read(long id) throws IOException {
        try (var file = new BufferedInputStream(Files.newInputStream(path(id)), 32768)) {
            var checksum = new CRC32C();
            var in = new DataInputStream(new CheckedInputStream(file, checksum));
            if (in.readInt() != MAGIC || in.readInt() != x(id) || in.readInt() != z(id)) {
                throw new StreamCorruptedException("Wrong terrain region");
            }
            int count = in.readInt();
            if (count < 0 || count > 256) throw new StreamCorruptedException("Bad chunk count");
            int[] lengths = new int[256], checksums = new int[256];
            long remaining = Files.size(path(id))-20L-count*9L;
            int last = -1;
            for (int i = 0; i < count; i++) {
                int slot = in.readUnsignedByte(), len = in.readInt();
                if (slot <= last || len < 1 || len > remaining) {
                    throw new StreamCorruptedException("Bad terrain index");
                }
                remaining -= len;
                lengths[slot] = len;
                checksums[slot] = in.readInt();
                last = slot;
            }
            if ((int) checksum.getValue() != in.readInt()) throw new StreamCorruptedException("Bad terrain index CRC");
            Region r = new Region();
            DataInputStream data = new DataInputStream(file);
            for (int i = 0; i < 256; i++) {
                if (lengths[i] == 0) continue;
                byte[] frame = new byte[lengths[i]];
                data.readFully(frame);
                if (crc(frame) == checksums[i]) r.set(i, frame);
                else rejected++;
            }
            if (data.read() != -1) throw new StreamCorruptedException("Unexpected trailing terrain data");
            return r;
        }
    }

    private void flush(long id, Region r, boolean closing) throws IOException {
        if (!closing) LockSupport.parkNanos(nextWrite - System.nanoTime());
        nextWrite = System.nanoTime() + 32_000_000L;
        Path target = path(id);
        // Only the lock owner uses this path. Reuse an unfinished temp file after a crash.
        Path staging = directory.resolve("pending.vdc.tmp");
        try {
            try (var channel = FileChannel.open(staging, StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                 var data = new BufferedOutputStream(Channels.newOutputStream(channel), 32768)) {
                var checksum = new CRC32C();
                var out = new DataOutputStream(new CheckedOutputStream(data, checksum));
                int count = 0;
                for (byte[] entry : r.entries) if (entry != null) count++;
                out.writeInt(MAGIC);
                out.writeInt(x(id));
                out.writeInt(z(id));
                out.writeInt(count);
                for (int i = 0; i < 256; i++) {
                    byte[] frame = r.entries[i];
                    if (frame == null) continue;
                    out.writeByte(i);
                    out.writeInt(frame.length);
                    out.writeInt(crc(frame));
                }
                out.writeInt((int) checksum.getValue());
                for (byte[] frame : r.entries) if (frame != null) data.write(frame);
                data.flush();
                channel.force(true);
            }
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            r.dirtyAt = 0;
            saved++;
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    @Override
    public void close() throws IOException {
        try (owner; lock; codec) {
            for (var entry : cache.entrySet()) {
                if (entry.getValue().dirtyAt != 0) flush(entry.getKey(), entry.getValue(), true);
            }
            cache.clear();
        }
    }
}
