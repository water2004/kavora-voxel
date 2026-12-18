package dev.kavora.shaders.vk;

import java.io.IOException;
import java.util.function.IntPredicate;

/** Named output roles. Temporal inputs opt into services, independently of how
 * a pack shades geometry, stores histories or composites the foreground. */
record Presentation(Integer color, Integer foreground, Resolve resolve) {
    record Resolve(String pass, Integer target) {}

    boolean display(int binding) {
        return color==binding || foreground!=null && foreground==binding;
    }
    boolean resolved(int binding) { return resolve!=null && resolve.target!=null && resolve.target==binding; }
    boolean boundary(Pass pass) { return resolve!=null && pass.name.equals(resolve.pass); }

    void validate(PackSpec pack) throws IOException {
        if (color==null || color.equals(foreground)) throw new IOException("Expected distinct presentation outputs");
        var data=pack.data;
        checkOutput(data.image(color));
        if (foreground!=null) checkOutput(data.image(foreground));
        if (pack.interpolation()!=pack.reads(Input.frameDepth))
            throw new IOException("present.motion and present.depth are a pair");
        if (pack.reads(Input.hdr)!=pack.reconstruction() || pack.reads(Input.reactive)!=pack.reconstruction())
            throw new IOException("present.hdr and present.reactive require a resolve boundary");
        if (resolve==null) return;
        if (!pack.interpolation() || resolve.target==null || resolve.pass==null)
            throw new IOException("Reconstruction requires motion, depth, a pass and an HDR target");
        var hdr=data.image(resolve.target);
        if (hdr.sampled<0 || hdr.format!=PackSpec.Format.rgba16f || hdr.size.length!=2 || !"1".equals(hdr.when)
                || hdr.publish!=null && !resolve.pass.equals(hdr.publish))
            throw new IOException("Expected an unconditional sampled 2D rgba16f resolve target");
        var pass=java.util.Arrays.stream(pack.steps).filter(this::boundary).findFirst()
                .orElseThrow(()->new IOException("Missing resolve pass "+resolve.pass));
        if (pass.kind!=Pass.Kind.program || !pass.when.equals("1") || pass.once || pass.changes!=null ||
                pass.requires.length!=0 || pass.workspace!=null || !pass.store.isEmpty())
            throw new IOException("Resolve must be a replaceable, unconditional program");
        if (!pack.schedule.available(SceneSpec.Stage.translucent,pass.index))
            throw new IOException("Cannot reconstruct before terrain is drawn");
    }

    // A service may replace the entire resolve pass. Only the sampled view
    // of its result survives that substitution, never the pack's private history.
    void checkProgram(PackSpec pack,Pass pass,IntPredicate used,IntPredicate writable) {
        if (resolve==null) return;
        var hdr=pack.data.image(resolve.target);
        boolean boundary=boundary(pass);
        if (boundary && !writable.test(hdr.binding))
            throw new IllegalArgumentException(pass+" does not write its resolve target");
        if (!boundary && (used.test(hdr.binding) || (hdr.previous>=0 && used.test(hdr.previous))))
            throw new IllegalArgumentException(pass+" accesses private resolve storage");
        if (used.test(hdr.sampled)) {
            for (var step:pack.steps) {
                if (step==pass) throw new IllegalArgumentException(pass+" samples the result before resolve");
                if (boundary(step)) break;
            }
        }
    }

    private static void checkOutput(PackSpec.Image image) throws IOException {
        if (image.previous>=0 || image.size.length!=2 || !image.when.equals("1") ||
                !(image.format==PackSpec.Format.r32ui || image.format==PackSpec.Format.rgba8))
            throw new IOException("Expected unconditional 2D presentation image, rgba8 or r32ui");
    }
}
