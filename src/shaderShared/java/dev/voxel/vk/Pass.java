package dev.voxel.vk;

import java.io.IOException;
import java.util.Map;

/** Scheduling is independent of shader stages and fixed function state. */
final class Pass {
    enum Phase { beforeTranslucent, beforeHand, composite }
    Phase phase=Phase.composite;
    enum Kind { program, acceleration, batch, reconstruct, copy }

    /** A snapshot of the current contents, independent of frame history. */
    static final class Copy {
        int source=-1, target=-1;
        void validate(PackSpec.Resources resources,String name) throws IOException {
            var from=resources.image(source);
            var to=resources.image(target);
            if (from==to || from.resolved || to.resolved || from.format!=to.format || from.size.length!=to.size.length ||
                    !from.usage.contains(PackSpec.Usage.transferSrc) || !to.usage.contains(PackSpec.Usage.transferDst))
                throw new IOException("Expected distinct transferSrc and transferDst images with equal formats in "+name);
        }
    }
    enum Scalar { f32, i32, u32 }
    record Constant(Scalar type,String value) {}

    String name;
    Kind kind=Kind.program;
    Program program;
    Copy copy;
    String[] work={};
    Constant[] push={};
    String[] requires = {};
    String[] defines = {};
    String[] extensions = {};
    String when = "1", checkpoint = "0";
    String[] changes;
    boolean once;
    TrianglePlan triangles;
    PrimitivePlan primitives;
    String workspace;
    Map<String,String> store = Map.of();
    transient int index;
    int ordinal() { return index; }

    void validate(PackSpec.Resources resources) throws IOException {
        if ((kind==Kind.program || kind==Kind.reconstruct)!=(program!=null))
            throw new IOException("Unexpected or missing program in "+name);
        if ((kind==Kind.copy)!=(copy!=null)) throw new IOException("Unexpected or missing copy in "+name);
        if (copy!=null) copy.validate(resources,name);
        if (program==null) {
            if (work.length!=0 || push.length!=0) throw new IOException("Unexpected program arguments in "+name);
            return;
        }
        program.validate(name,resources,work.length);
        for(var word:push) if (word.type()==null || word.value()==null)
            throw new IOException("Invalid constant in "+name);
    }

    @Override public String toString() { return name; }
}
