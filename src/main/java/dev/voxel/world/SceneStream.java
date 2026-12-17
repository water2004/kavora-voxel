package dev.voxel.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Append-only scene data for one resource generation. A GPU consumer
 * tracks its own submitted cursor, never a pointer into this buffer. */
public final class SceneStream {
    private ByteBuffer data = allocate(4096);
    private int generation;

    private static ByteBuffer allocate(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    /** Complete the write before calling append again. Growth replaces the storage. */
    public ByteBuffer append(int bytes) {
        int end = Math.addExact(data.position(),bytes);
        if (end>data.capacity()) {
            int capacity = (int)Math.min(Integer.MAX_VALUE,Math.max(end,2L*data.capacity()));
            data = allocate(capacity).put(data.flip());
        }
        ByteBuffer slice = data.slice(data.position(),bytes).order(data.order());
        data.position(end);
        return slice;
    }

    public void reset() {
        generation++;
        data.clear();
    }

    public int generation() { return generation; }
    public int bytes() { return data.position(); }
    public ByteBuffer tail(int start) { return data.slice(start,bytes()-start); }
}
