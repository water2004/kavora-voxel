package dev.voxel.vk;

import java.util.Map;

/** One ordered operation. Groups are actual workgroup counts, independent of local size. */
final class Pass {
    enum Kind { compute, draw, raster, acceleration, batch, reconstruct }
    enum Topology { triangles, strip }
    enum Blend { replace, alpha, additive }
    enum Compare { less, greater, lessEqual, greaterEqual }
    static final class Draw {
        String vertex, fragment, vertices, instances = "1";
        Topology topology = Topology.triangles;
        Compare compare = Compare.less;
        Blend blend = Blend.replace;
        boolean load;
        int[] colors = {};
        int depth = -1;
        transient PackSpec.Image[] targets;

        void validate(PackSpec.Image[] images) throws java.io.IOException {
            if (vertex==null || fragment==null || vertices==null || instances==null || topology==null ||
                    compare==null || blend==null || colors==null || colors.length==0 && depth<0)
                throw new java.io.IOException("Incomplete draw operation");
            targets=new PackSpec.Image[colors.length+(depth<0?0:1)];
            var seen=new java.util.HashSet<Integer>();
            for(int i=0;i<targets.length;i++) {
                boolean z=i==colors.length;
                int id=z?depth:colors[i];
                for(var image:images) if (image.binding==id) targets[i]=image;
                if (!seen.add(id) || targets[i]==null || targets[i].depth()!=z || targets[i].size.length!=2)
                    throw new java.io.IOException("Invalid draw attachment "+id);
                targets[i].attachment=true;
            }
        }
    }
    Draw draw;
    String name, shader;
    Kind kind = Kind.compute;
    String[] requires = {};
    String[] defines = {};
    String[] extensions = {};
    String[] groups = {"w/8", "h/8"};
    String when = "1", checkpoint = "0";
    String[] changes;
    boolean once;
    TrianglePlan triangles;
    PrimitivePlan primitives;
    String workspace;
    Map<String,String> store = Map.of();
    transient int index;
    int ordinal() { return index; }

    @Override public String toString() { return name; }
}
