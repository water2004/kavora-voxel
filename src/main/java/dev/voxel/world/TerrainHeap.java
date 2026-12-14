package dev.voxel.world;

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
