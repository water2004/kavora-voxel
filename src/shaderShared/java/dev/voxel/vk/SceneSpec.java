package dev.voxel.vk;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

/** Programs consume the vertex stream of the original game draw. */
public final class SceneSpec {
    public enum Stage {
        opaque(1), actor(0), shadow(0), translucent(1), hand(0);
        public final int primaryColors;
        Stage(int primaryColors) { this.primaryColors=primaryColors; }
    }
    // Optional flat vertex inputs. Ref is one-based within scene.actors or
    // scene.hands. All other fields can be requested without a mesh snapshot.
    public enum Attribute {
        ObjectRef, ObjectInfo, ObjectKey, ObjectMaterial,
        /** Atlas-space centroid of the original four UVs, before Sodium's inset. */
        QuadMidUV
    }
    public record Program(String vertex,String fragment,java.util.List<Attribute> attributes,String[] targets) {}

    public record Rule(String[] select,int value,int group) {}
    public static final class Surfaces {
        public Rule[] blocks={}, materials={}, sprites={};
        public int[] keepBlock={};
        public int defaultValue;

        private static int tag(int value) throws IOException {
            // Sodium CompactChunkVertex reserves three of the eight material bits.
            if ((value&~31)!=0) throw new IOException("Compact terrain tag outside 0..31: "+value);
            return value;
        }

        void validate() throws IOException {
            tag(defaultValue);
            for (int value:keepBlock) tag(value);
            for (Rule[] table:java.util.List.of(blocks,materials,sprites)) for (var r:table) {
                tag(r.value);
                if ((r.group&~3)!=0 || r.select.length==0) throw new IOException("Invalid face group or selector");
                for (String key:r.select) {
                    if (!key.matches("(?:[a-z0-9_.-]+:)?[a-z0-9_./*-]+") &&
                        !(table==blocks && key.matches("@(plant|leaves|emitting|ice|stained_glass)")))
                        throw new IOException("Invalid surface selector "+key);
                }
            }
        }
    }

    public record Shadow(int resolution,float width,float depth) {
        public Shadow {
            if (resolution<1 || !(width>0) || !(depth>0) || !Float.isFinite(depth) || !Float.isFinite(width))
                throw new IllegalArgumentException("Invalid shadow projection");
        }
    }
    public Shadow shadow;
    public record Attachment(String format,boolean lab) {}
    public Map<String,Attachment> attachments=Map.of();
    private static final String[] NONE={};
    public String[] targets(Stage stage) {
        var program=sources.get(stage);
        return program==null ? NONE : program.targets;
    }
    private void validateTargets() throws IOException {
        var existing=new java.util.HashSet<String>();
        for (var stage:Stage.values()) {
            var used=new java.util.HashSet<String>();
            boolean conditional=false;
            for (String name:targets(stage)) {
                var definition=attachments.get(name);
                if (!name.matches("[a-zA-Z][a-zA-Z0-9_]*") || definition==null || !used.add(name))
                    throw new IOException("Invalid draw target "+name);
                var format=RenderLayout.Format.valueOf(definition.format);
                if (!definition.format.matches("rgba8|rgba16|rgba16f|r32f|rg16f|rgba32f|r32ui") || stage==Stage.shadow)
                    throw new IOException("Unsupported draw format "+definition.format+" for "+stage);
                if (format.integer && stage==Stage.translucent)
                    throw new IOException("Integer targets cannot use source-alpha blending");
                if (stage==Stage.hand && (definition.lab || existing.contains(name)))
                    throw new IOException("Hand targets are independent display-sized attachments");
                if (conditional && !definition.lab) throw new IOException("Conditional targets must come last");
                conditional=definition.lab;
                existing.add(name);
            }
        }
        if (!existing.equals(attachments.keySet())) throw new IOException("Unused scene attachments");
    }

    private String surfaces;
    public transient Surfaces tags=new Surfaces();
    private Map<String,Program> programs=Map.of();
    private final transient Map<Stage,Program> sources=new EnumMap<>(Stage.class);

    public boolean tagged() { return surfaces!=null; }
    public boolean usesLab() { return attachments.values().stream().anyMatch(Attachment::lab); }
    public Program program(Stage stage) { return sources.get(stage); }
    public java.util.List<Attribute> attributes(Stage stage) {
        var p=program(stage);
        return p==null ? java.util.List.of() : p.attributes;
    }

    static SceneSpec open(RenderLayout spec) throws IOException {
        var scene=RenderLayout.read(spec.root,"graph/scene.json",SceneSpec.class);
        scene.tags=RenderLayout.read(spec.root,scene.surfaces,Surfaces.class);
        scene.tags.validate();
        for (var entry:scene.programs.entrySet()) {
            Stage stage=Stage.valueOf(entry.getKey());
            var p=entry.getValue();
            var attributes=p.attributes==null ? java.util.List.<Attribute>of() : p.attributes;
            var seen=java.util.EnumSet.noneOf(Attribute.class);
            for (var a:attributes) {
                if (a==null || !seen.add(a)) throw new IOException("Unknown or repeated vertex attribute in "+stage);
                boolean supported=switch(a) {
                    case QuadMidUV -> stage==Stage.opaque || stage==Stage.translucent;
                    default -> stage==Stage.actor || stage==Stage.hand;
                };
                if (!supported) throw new IOException(a+" is not available in "+stage);
            }
            scene.sources.put(stage,new Program(java.nio.file.Files.readString(spec.file("programs/"+p.vertex)),
                    java.nio.file.Files.readString(spec.file("programs/"+p.fragment)),
                    java.util.List.copyOf(attributes),p.targets==null?NONE:p.targets));
        }
        scene.validateTargets();
        if ((scene.shadow!=null)!=scene.sources.containsKey(Stage.shadow))
            throw new IOException("Declare shadow projection and shadow program together");
        return scene;
    }
}
