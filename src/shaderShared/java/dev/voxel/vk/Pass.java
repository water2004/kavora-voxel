package dev.voxel.vk;

import java.util.Map;

/** One ordered operation. Groups are actual workgroup counts, independent of local size. */
final class Pass {
    enum Kind { compute, raster, acceleration, batch, reconstruct }
    enum Feature { base, matrix, rays, exports }
    String name, shader;
    Kind kind = Kind.compute;
    Feature requires = Feature.base;
    String[] defines = {};
    String[] extensions = {};
    String[] groups = {"w/8", "h/8"};
    String when = "1", checkpoint = "0";
    String[] changes;
    boolean once;
    String workspace;
    Map<String,String> store = Map.of();
    transient int index;
    int ordinal() { return index; }

    boolean shouldCompile(boolean matrices, boolean rays, boolean exports) {
        return shader != null && switch (requires) {
            case base -> true;
            case matrix -> matrices;
            case rays -> rays;
            case exports -> exports;
        };
    }
    @Override public String toString() { return name; }
}
