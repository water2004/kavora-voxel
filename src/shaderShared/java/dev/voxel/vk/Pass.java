package dev.voxel.vk;

import java.io.IOException;

/** Scheduling is independent of shader stages and fixed function state. */
final class Pass {
    enum Kind { program, acceleration, batch }

    String name;
    Kind kind=Kind.program;
    Program program;
    String[] work={};
    String[] requires = {};
    String[] defines = {};
    String[] extensions = {};
    String when = "1", checkpoint = "0";
    String[] changes;
    boolean once;
    TrianglePlan triangles;
    String workspace;
    transient int index;
    int ordinal() { return index; }

    void validate(RenderLayout.Resources resources) throws IOException {
        if ((kind==Kind.program)!=(program!=null))
            throw new IOException("Unexpected or missing program in "+name);
        if (program==null) {
            if (work.length!=0) throw new IOException("Unexpected program arguments in "+name);
            return;
        }
        program.validate(name,resources,work.length);
    }

    @Override public String toString() { return name; }
}
