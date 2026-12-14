package dev.voxel.world;

import java.nio.file.Path;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.*;

import static dev.voxel.world.DistantStore.*;

/** Non-blocking client bridge. No disk, model access or compression while holding the queue lock. */
final class DistantArchive implements AutoCloseable {
    // Bound the backlog in bytes. One variable-size record can cross this mark.
    private static final int HIGH_WATER = 4 << 20;
    // One writer including across reconnects. A slow disk cannot accumulate unbounded sessions.
    private static final Executor IO = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), Thread.ofPlatform().daemon().name("Voxel distant cache").factory());

    private final LinkedHashMap<Long, BitSet> requests = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DistantChunk> writes = new LinkedHashMap<>();
    private final LinkedHashSet<Long> detailRequests = new LinkedHashSet<>();
    private final LinkedHashMap<Long, SurfaceRecord> details = new LinkedHashMap<>();
    private final boolean surfaces;
    private long detailRead = Long.MIN_VALUE;
    private int detailBytes;
    private final LinkedHashMap<Long, DistantChunk> ready = new LinkedHashMap<>();
    private int readyBytes, writeBytes;
    private long active = Long.MIN_VALUE;
    private boolean closing;
    private volatile Throwable failure;
    private volatile long rejected;
    final CompletableFuture<Void> closed = new CompletableFuture<>();

    DistantArchive(Path directory, boolean surfaces) {
        this.surfaces = surfaces;
        if (directory == null) {
            fail(new IllegalStateException("No world identity, rendering observed terrain without an archive"));
            return;
        }
        try {
            IO.execute(() -> run(directory));
        } catch (RejectedExecutionException full) {
            fail(full);
        }
    }

    Throwable failure() { return failure; }
    long rejected() { return rejected; }

    synchronized boolean request(int x, int z, boolean all) {
        if (closing || failure != null) return false;
        long k = key(x, z);
        if (!all && (ready.containsKey(k) || active == k)) return true;
        long region = all ? k : region(k);
        var bits = requests.get(region);
        if (bits == null) {
            if (requests.size() >= 1024) return false;
            requests.put(region, bits = new BitSet(256));
        }
        if (all) bits.set(0, 256);
        else bits.set(slot(k));
        notify();
        return true;
    }

    synchronized boolean requestSurface(long k) {
        if (closing || failure != null || !surfaces || detailRequests.size() >= 256) return false;
        if (detailRead != k && !details.containsKey(k)) detailRequests.add(k);
        notify();
        return true;
    }

    synchronized Map.Entry<Long, SurfaceRecord> pollSurface() {
        var entry = details.pollFirstEntry();
        if (entry != null) {
            detailBytes -= entry.getValue().weight();
            notify();
        }
        return entry;
    }

    synchronized boolean reading() {
        return !requests.isEmpty() || active != Long.MIN_VALUE || !ready.isEmpty()
                || !detailRequests.isEmpty() || detailRead != Long.MIN_VALUE || !details.isEmpty();
    }

    synchronized boolean space() {
        return failure != null || (writes.size() < 256 && writeBytes < HIGH_WATER);
    }

    synchronized void observed(long k, DistantChunk chunk) {
        if (closing || failure != null) return;
        // A newer observation supersedes both queued and in-flight reads.
        if (active == k) active = Long.MIN_VALUE;
        BitSet pending = requests.get(region(k));
        if (pending != null) {
            pending.clear(slot(k));
            if (pending.isEmpty()) requests.remove(region(k));
        }
        var stale = ready.remove(k);
        if (stale != null) readyBytes -= stale.weight;
        if (detailRead == k) detailRead = Long.MIN_VALUE;
        detailRequests.remove(k);
        var old = details.remove(k);
        if (old != null) detailBytes -= old.weight();
        var previous = writes.put(k, chunk);
        writeBytes += chunk.weight - (previous == null ? 0 : previous.weight);
        notify();
    }

    synchronized Map.Entry<Long, DistantChunk> poll() {
        var e = ready.pollFirstEntry();
        if (e != null) {
            readyBytes -= e.getValue().weight;
            notify();
        }
        return e;
    }

    synchronized void cancelRequests() {
        requests.clear();
        ready.clear();
        readyBytes = 0;
        active = Long.MIN_VALUE;
    }

    @Override
    public synchronized void close() {
        closing = true;
        cancelRequests();
        cancelSurfaces();
        notify();
    }

    synchronized void cancelSurfaces() {
        detailRead = Long.MIN_VALUE;
        detailRequests.clear();
        details.clear();
        detailBytes = 0;
    }

    private void run(Path directory) {
        try (var store = new DistantStore(directory)) {
            boolean preferDetail = true;
            int consecutiveWrites = 0;
            long flushAt = System.nanoTime();
            while (true) {
                if (System.nanoTime() - flushAt >= 0) {
                    store.flushDue();
                    rejected = store.rejected;
                    flushAt = System.nanoTime() + 40_000_000L;
                }
                Map.Entry<Long, DistantChunk> write = null;
                boolean detail = false;
                long read = Long.MIN_VALUE;
                DistantChunk snapshot = null;
                synchronized (this) {
                    boolean room = !requests.isEmpty() && ready.size() < 256 && readyBytes < HIGH_WATER;
                    boolean focus = !detailRequests.isEmpty() && detailBytes < HIGH_WATER;
                    if (!writes.isEmpty() && ((!room && !focus) || consecutiveWrites < 8)) {
                        write = writes.pollFirstEntry();
                        writeBytes -= write.getValue().weight;
                        consecutiveWrites++;
                    } else if (focus && (preferDetail || !room)) {
                        detail = true;
                        preferDetail = false;
                        detailRead = read = detailRequests.removeFirst();
                        snapshot = writes.get(read);
                        consecutiveWrites = 0;
                    } else if (room) {
                        preferDetail = true;
                        var entry = requests.firstEntry();
                        var bits = entry.getValue();
                        int slot = bits.nextSetBit(0);
                        bits.clear(slot);
                        if (bits.isEmpty()) requests.pollFirstEntry();
                        active = read = chunk(entry.getKey(), slot);
                        snapshot = writes.get(read);
                        consecutiveWrites = 0;
                    } else if (closing) {
                        break;
                    } else {
                        wait(50L);
                        continue;
                    }
                }
                if (write != null) {
                    store.put(write.getKey(),write.getValue());
                } else if (detail) {
                    if (snapshot == null) snapshot = store.get(read);
                    var surface = snapshot==null ? SurfaceRecord.EMPTY : SurfaceRecord.extract(snapshot);
                    synchronized (this) {
                        if (detailRead == read) {
                            details.put(read,surface);
                            detailBytes += surface.weight();
                        }
                        detailRead = Long.MIN_VALUE;
                    }
                } else {
                    if (snapshot == null) snapshot = store.get(read);
                    synchronized (this) {
                        if (active == read && snapshot != null && !ready.containsKey(read)) {
                            ready.put(read, snapshot);
                            readyBytes += snapshot.weight;
                        }
                        active = Long.MIN_VALUE;
                    }
                }
            }
            rejected = store.rejected;
        } catch (Exception e) {
            fail(e);
            return;
        }
        closed.complete(null);
    }

    private void fail(Exception cause) {
        failure = cause;
        synchronized (this) {
            cancelRequests();
            cancelSurfaces();
            writes.clear();
            writeBytes = 0;
        }
        closed.completeExceptionally(cause);
    }
}
