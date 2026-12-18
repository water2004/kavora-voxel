package dev.voxel.vk;

import java.io.IOException;
import java.util.function.IntPredicate;

/** Output bindings shared by native TAA, reconstruction and presentation. */
record Presentation(Integer color, Integer foreground, Resolve resolve) {
    record Resolve(String pass, Integer target) {}

    boolean display(int binding) {
        return color==binding || foreground!=null && foreground==binding;
    }
    boolean resolved(int binding) { return resolve.target==binding; }
    boolean boundary(Pass pass) { return pass.name.equals(resolve.pass); }

    void validate(RenderLayout layout) throws IOException {
        if (color==null || color.equals(foreground)) throw new IOException("Expected distinct presentation outputs");
        var data=layout.data;
        checkOutput(data.image(color));
        if (foreground!=null) checkOutput(data.image(foreground));
        if (!layout.reads(Input.motion) || !layout.reads(Input.frameDepth) || !layout.reads(Input.hdr)
                || !layout.reads(Input.reactive) || resolve==null || resolve.target==null || resolve.pass==null)
            throw new IOException("Expected depth, motion, HDR, reactive mask and temporal resolve");
        var hdr=data.image(resolve.target);
        if (hdr.sampled<0 || hdr.format!=RenderLayout.Format.rgba16f || hdr.size.length!=2 || !"1".equals(hdr.when)
                || hdr.publish!=null && !resolve.pass.equals(hdr.publish))
            throw new IOException("Expected an unconditional sampled 2D rgba16f resolve target");
        var pass=java.util.Arrays.stream(layout.steps).filter(this::boundary).findFirst()
                .orElseThrow(()->new IOException("Missing resolve pass "+resolve.pass));
        if (pass.kind!=Pass.Kind.program || !pass.when.equals("1") || pass.once || pass.changes!=null ||
                pass.requires.length!=0 || pass.workspace!=null)
            throw new IOException("Resolve must be a replaceable, unconditional program");
    }

    // SDK reconstruction replaces the resolve pass. Consumers can still
    // sample the result, but cannot borrow TAA history.
    void checkProgram(RenderLayout layout,Pass pass,IntPredicate used,IntPredicate writable) {
        var hdr=layout.data.image(resolve.target);
        boolean boundary=boundary(pass);
        if (boundary && !writable.test(hdr.binding))
            throw new IllegalArgumentException(pass+" does not write its resolve target");
        if (!boundary && (used.test(hdr.binding) || (hdr.previous>=0 && used.test(hdr.previous))))
            throw new IllegalArgumentException(pass+" accesses private resolve storage");
        if (used.test(hdr.sampled)) {
            for (var step:layout.steps) {
                if (step==pass) throw new IllegalArgumentException(pass+" samples the result before resolve");
                if (boundary(step)) break;
            }
        }
    }

    private static void checkOutput(RenderLayout.Image image) throws IOException {
        if (image.previous>=0 || image.size.length!=2 || !image.when.equals("1") ||
                !(image.format==RenderLayout.Format.r32ui || image.format==RenderLayout.Format.rgba8))
            throw new IOException("Expected unconditional 2D presentation image, rgba8 or r32ui");
    }
}
