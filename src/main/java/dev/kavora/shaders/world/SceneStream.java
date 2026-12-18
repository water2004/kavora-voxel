package dev.kavora.shaders.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Scene data for one resource generation. A GPU consumer
 * tracks its own submitted cursor, never a pointer into this buffer. */
public final class SceneStream {
    private ByteBuffer data = allocate(4096);
    private int generation;
    private static final int PAGE=4096;
    private final java.util.BitSet dirty=new java.util.BitSet();

    public ByteBuffer rewrite(int start,int bytes) {
        if (start<0 || bytes<=0 || start>data.position()-bytes) throw new IndexOutOfBoundsException();
        dirty.set(start/PAGE,(start+bytes-1)/PAGE+1);
        return data.slice(start,bytes).order(data.order());
    }

    public void truncate(int end) {
        if (end>bytes()) throw new IndexOutOfBoundsException();
        data.position(end);
    }

    public int nextChange(int offset) {
        int page=dirty.nextSetBit(offset/PAGE);
        return page<0?Integer.MAX_VALUE:page*PAGE;
    }

    public int changeEnd(int offset) {
        return (int)Math.min(bytes(),(long)dirty.nextClearBit(offset/PAGE)*PAGE);
    }

    public void published() { dirty.clear(); }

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
        dirty.clear();
        data.clear();
    }

    public int generation() { return generation; }
    public int bytes() { return data.position(); }
    public ByteBuffer tail(int start) { return data.slice(start,bytes()-start); }
}
