package dev.voxel.vk;

import java.util.Map;

/** One ordered operation. Groups are actual workgroup counts, independent of local size. */
final class Pass {
    enum Kind { compute, raster, acceleration, batch, reconstruct }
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
