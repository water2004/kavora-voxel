package dev.kavora.shaders.vk;

import java.io.IOException;
import java.util.List;

/** Pack policy for the accepted terrain triangle stream. Rules are
 * evaluated in order. Unmatched quads are not inserted into the BLAS. */
record TrianglePlan(List<Rule> ranges, Payload payload, List<Field> attributes) {
    enum Layer { solid, cutout, translucent }
    enum Intersection { omit, opaque, candidate }
    enum Payload { none, candidates, all }
    enum Field {
        position(8), color(4), uv(4), light(4);
        final int words;
        Field(int words) { this.words=words; }
    }
    record Rule(Layer layer,int[] tags,Intersection mode) {}

    void validate() throws IOException {
        if (ranges==null || ranges.isEmpty() || payload==null || attributes==null ||
                (payload==Payload.none && !attributes.isEmpty()) ||
                attributes.stream().distinct().count()!=attributes.size() || attributes.contains(null))
            throw new IOException("Invalid acceleration payload or triangle ranges");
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

    int stride() {
        int words=1; // layer and face tag
        for (var field:attributes) words+=field.words;
        return words;
    }
}
