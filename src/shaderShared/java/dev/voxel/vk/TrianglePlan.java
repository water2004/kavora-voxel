package dev.voxel.vk;

import java.io.IOException;
import java.util.List;

/** Optical behavior of the terrain rays. The first matching rule wins. */
record TrianglePlan(List<Rule> ranges) {
    enum Layer { solid, cutout, translucent }
    enum Intersection { opaque, cutout, foliage, glass }
    record Rule(Layer layer,int[] tags,Intersection mode) {}

    void validate() throws IOException {
        if (ranges==null || ranges.isEmpty()) throw new IOException("Missing terrain triangle ranges");
        for (var r:ranges) {
            if (r==null || r.layer==null || r.mode==null) throw new IOException("Invalid terrain triangle rule");
            if (r.tags!=null) for (int tag:r.tags) if ((tag&~31)!=0)
                throw new IOException("Terrain tag outside the compact vertex format: "+tag);
        }
    }

    Intersection[][] compile() {
        var table=new Intersection[Layer.values().length][32];
        for (var r:ranges.reversed()) {
            var row=table[r.layer.ordinal()];
            if (r.tags==null) java.util.Arrays.fill(row,r.mode);
            else for (int tag:r.tags) row[tag]=r.mode;
        }
        return table;
    }
}
