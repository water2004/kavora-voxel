package dev.kavora.shaders.world;

import java.util.TreeMap;
import java.util.TreeSet;

/** Best fit with adjacent free ranges coalesced. All offsets and sizes are in bytes. */
final class TerrainHeap {
    private final TreeMap<Integer,Integer> address=new TreeMap<>();
    private final TreeMap<Integer,TreeSet<Integer>> length=new TreeMap<>();
    private final int bytes;

    TerrainHeap(int bytes) { this.bytes=bytes; clear(); }

    void clear() {
        address.clear();
        length.clear();
        add(0,bytes);
    }

    private void add(int start,int size) {
        if (size<=0) return;
        address.put(start,size);
        length.computeIfAbsent(size,k->new TreeSet<>()).add(start);
    }

    private void remove(int start,int size) {
        address.remove(start);
        var list=length.get(size);
        list.remove(start);
        if (list.isEmpty()) length.remove(size);
    }

    // Coarse pages usually live much longer than refinements. Grow them
    // from the other end so retiring nearby details frees contiguous space.
    // Both classes can use the entire heap.
    int takeCover(int size) {
        if (length.isEmpty() || length.lastKey()<size) return -1;
        for (var span:address.descendingMap().entrySet()) {
            int start=span.getKey(), n=span.getValue();
            if (n<size) continue;
            remove(start,n);
            add(start,n-size);
            return start+n-size;
        }
        throw new IllegalStateException("Inconsistent terrain heap");
    }

    int take(int size) {
        var span=length.ceilingEntry(size);
        if (span==null) return -1;
        int start=span.getValue().first(), n=span.getKey();
        remove(start,n);
        add(start+size,n-size);
        return start;
    }

    void release(int start,int size) {
        var next=address.get(start+size);
        if (next!=null) {
            remove(start+size,next);
            size+=next;
        }
        var prev=address.lowerEntry(start);
        if (prev!=null && prev.getKey()+prev.getValue()==start) {
            remove(prev.getKey(),prev.getValue());
            start=prev.getKey();
            size+=prev.getValue();
        }
        add(start,size);
    }
}
