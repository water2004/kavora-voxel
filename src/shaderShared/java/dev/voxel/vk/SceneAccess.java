package dev.voxel.vk;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import dev.voxel.vk.SceneSpec.Stage;

/** The graph is ordered. A scene draw may only observe data already available
 * at its boundary, never a future capture disguised as the main color target. */
final class SceneAccess {
    private final Set<Integer> current=new HashSet<>(), histories=new HashSet<>(), assets=new HashSet<>();

    SceneAccess(PackSpec pack) {
        var spec=pack.capture;
        if (spec==null) return;
        for (var stage:Stage.values()) for (var sampler:spec.samplers(stage).values()) {
            if (sampler.after()!=null) current.add(sampler.binding());
            else if (Arrays.stream(pack.data.images).anyMatch(t->t.previous==sampler.binding()))
                histories.add(sampler.binding());
            else assets.add(sampler.binding());
        }
    }
    boolean empty() { return histories.isEmpty() && assets.isEmpty() && current.isEmpty(); }
    boolean current(PackSpec.Image image) { return current.contains(image.sampled>=0?image.sampled:image.binding); }
    boolean history(PackSpec.Image image) { return histories.contains(image.previous); }
    boolean asset(int binding) { return assets.contains(binding); }

    static void validate(PackSpec spec) throws IOException {
        for (var stage:Stage.values()) for (var entry:spec.capture.samplers(stage).entrySet()) {
            var sampler=entry.getValue();
            int binding=sampler.binding();
            var label=stage+" sampler "+entry.getKey()+" ("+binding+")";
            if (spec.port(binding)!=PackSpec.Port.sampler) throw new IOException("Expected sampled binding for "+label);
            var texture=Arrays.stream(spec.data.textures).filter(t->t.binding()==binding).findFirst().orElse(null);
            if (texture!=null) {
                if (sampler.after()!=null || texture.requires()!=null && texture.requires().length!=0)
                    throw new IOException("Scene textures must be unconditional assets: "+label);
                continue;
            }
            var image=Arrays.stream(spec.data.images).filter(t->t.previous==binding || t.sampled==binding ||
                    t.binding==binding).findFirst().orElse(null);
            if (image==null || image.resolved || !"1".equals(image.when))
                throw new IOException("Expected an unconditional pack image for "+label);
            if (image.previous==binding) {
                if (sampler.after()!=null) throw new IOException("Published history has no same-frame producer: "+label);
                continue;
            }
            var producer=Arrays.stream(spec.steps).filter(p->p.name.equals(sampler.after())).findFirst().orElse(null);
            var latest=switch(stage) {
                case translucent -> Pass.Phase.beforeTranslucent;
                case hand -> spec.handLayer()?Pass.Phase.beforeHand:null;
                default -> null;
            };
            if (producer==null || latest==null || producer.phase.compareTo(latest)>0)
                throw new IOException("Missing or late producer for "+label+" after "+sampler.after());
            if (!canWrite(producer,image))
                throw new IOException(producer+" does not target image "+image.binding+" for "+label);
        }
    }

    private static boolean canWrite(Pass producer,PackSpec.Image image) {
        if (producer.copy!=null) return producer.copy.target==image.binding;
        if (producer.program==null) return false;
        var state=producer.program.graphics;
        return state!=null && (state.depth!=null && state.depth.target==image.binding ||
                Arrays.stream(state.colors).anyMatch(c->c.target==image.binding)) ||
                image.usage.contains(PackSpec.Usage.storage);
    }

    // Validate storage targets against compiled shader resources. Attachments
    // and copies have explicit destinations, so their validation is offline.
    static void checkWrites(PackSpec spec,Pass pass,java.util.function.IntPredicate writable) {
        if (spec.capture==null || pass.phase==Pass.Phase.composite) return;
        for (var stage:Stage.values()) for (var sampler:spec.capture.samplers(stage).values()) {
            if (!pass.name.equals(sampler.after())) continue;
            for (var image:spec.data.images) if (image.sampled==sampler.binding()) {
                var state=pass.program.graphics;
                if (state!=null && Arrays.stream(state.colors).anyMatch(c->c.target==image.binding)) continue;
                if (!writable.test(image.binding))
                    throw new IllegalArgumentException(pass+" does not bind writable image "+image.binding);
            }
        }
    }

    static void checkRead(PackSpec spec,Pass pass,int binding) {
        if (pass.phase==Pass.Phase.composite) return;
        for (var entry:spec.imports.entrySet()) {
            if (entry.getValue()!=binding) continue;
            var input=entry.getKey();
            boolean hand=input==Input.handColor || input==Input.handDepth;
            boolean translucentOnly=false;
            if (input.path().startsWith("attachment.")) {
                var name=input.path().substring("attachment.".length());
                hand=Arrays.asList(spec.capture.hand).contains(name);
                translucentOnly=Arrays.asList(spec.capture.translucent).contains(name) &&
                        !Arrays.asList(spec.capture.opaque).contains(name) && !Arrays.asList(spec.capture.actor).contains(name);
            }
            if (hand || translucentOnly && pass.phase==Pass.Phase.beforeTranslucent)
                throw new IllegalArgumentException(pass+" reads "+input.path()+" before capture");
        }
    }
}
