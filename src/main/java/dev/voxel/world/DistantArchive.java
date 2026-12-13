package dev.voxel.world;

import java.nio.file.Path;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;

import static dev.voxel.world.DistantStore.*;

/** Non-blocking client bridge. No disk, model access or compression while holding the queue lock. */
final class DistantArchive implements AutoCloseable {
    // Reserve space for the next accepted record. The owner never waits for client-side draining.
    private static final int HIGH_WATER = (4 << 20) - DistantChunk.MAX_WEIGHT;
    // One writer including across reconnects. A slow disk cannot accumulate unbounded sessions.
    private static final Executor IO = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), Thread.ofPlatform().daemon().name("Voxel distant cache").factory());

    private final LinkedHashMap<Long, BitSet> requests = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DistantChunk> writes = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DistantChunk> ready = new LinkedHashMap<>();
    private int readyBytes, writeBytes;
    private long active = Long.MIN_VALUE;
    private boolean closing;
    private volatile Throwable failure;
    private volatile long rejected;
    final CompletableFuture<Void> closed = new CompletableFuture<>();

    DistantArchive(Path directory) {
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

    synchronized boolean reading() {
        return !requests.isEmpty() || active != Long.MIN_VALUE || !ready.isEmpty();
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
        notify();
    }

    private void run(Path directory) {
        try (var store = new DistantStore(directory)) {
            int consecutiveWrites = 0;
            long flushAt = System.nanoTime();
            while (true) {
                if (System.nanoTime() - flushAt >= 0) {
                    store.flushDue();
                    rejected = store.rejected;
                    flushAt = System.nanoTime() + 40_000_000L;
                }
                Map.Entry<Long, DistantChunk> write = null;
                long read = Long.MIN_VALUE;
                DistantChunk snapshot = null;
                synchronized (this) {
                    boolean room = !requests.isEmpty() && ready.size() < 256 && readyBytes < HIGH_WATER;
                    if (!writes.isEmpty() && (!room || consecutiveWrites < 8)) {
                        write = writes.pollFirstEntry();
                        writeBytes -= write.getValue().weight;
                        consecutiveWrites++;
                    } else if (room) {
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
                    store.put(write.getKey(), write.getValue());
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
            writes.clear();
            writeBytes = 0;
        }
        closed.completeExceptionally(cause);
    }
}
