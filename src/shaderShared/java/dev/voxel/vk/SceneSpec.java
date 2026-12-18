package dev.voxel.vk;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

/** Programs consume the vertex stream of the original game draw. */
public final class SceneSpec {
    public enum Stage {
        opaque(false,1), actor(false,0), shadow(false,0), translucent(true,1), hand(true,0);
        final boolean scheduled;
        public final int primaryColors;
        Stage(boolean scheduled,int primaryColors) { this.scheduled=scheduled; this.primaryColors=primaryColors; }
    }
    // Optional flat vertex inputs. Ref is one-based within scene.actors or
    // scene.hands. All other fields can be requested without a mesh snapshot.
    public enum Attribute {
        ObjectRef, ObjectInfo, ObjectKey, ObjectMaterial,
        /** Atlas-space centroid of the original four UVs, before Sodium's inset. */
        QuadMidUV
    }
    /** Static textures and published histories are available at the start of a
     * frame. A current image also names the pass that makes it ready. */
    public enum OnSkip { required, zero, retain }
    public record Sampler(Integer binding,String after,OnSkip onSkip) {}
    public record Program(String vertex,String fragment,java.util.List<Attribute> attributes,Map<String,Sampler> samplers,String[] targets) {}

    public Map<String,Sampler> samplers(Stage stage) {
        var p=program(stage);
        return p==null ? Map.of() : p.samplers;
    }

    private final transient java.util.Set<Integer> volumes=new java.util.HashSet<>();
    public boolean volume(int binding) { return volumes.contains(binding); }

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

    public record Shadow(int resolution,float width,float depth,String angle,String when) {
        public Shadow {
            if (angle==null || when==null || resolution<1 || !(width>0) || !(depth>0) || !Float.isFinite(depth) || !Float.isFinite(width))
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
    Stage producer(Input input) {
        if (input==Input.handColor || input==Input.handDepth) return Stage.hand;
        if (input==Input.actorDepth) return Stage.shadow;
        if (input.path().startsWith("attachment.")) {
            String name=input.path().substring("attachment.".length());
            for (var stage:Stage.values()) for (String target:targets(stage))
                if (target.equals(name)) return stage;
            throw new IllegalArgumentException("No producer for "+name);
        }
        return Stage.opaque;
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
                var format=PackSpec.Format.valueOf(definition.format);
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

    static SceneSpec open(PackSpec spec) throws IOException {
        var json=PackSpec.read(spec.root,"graph/scene.json",com.google.gson.JsonObject.class);
        PackSpec.keys(json,"graph/scene.json","shadow","attachments","surfaces","programs");
        if (json.has("programs")) for (var e:json.getAsJsonObject("programs").entrySet()) {
            var program=e.getValue().getAsJsonObject();
            PackSpec.keys(program,e.getKey(),"vertex","fragment","attributes","samplers","targets");
            if (program.has("samplers")) for (var read:program.getAsJsonObject("samplers").entrySet()) {
                var sampler=read.getValue().getAsJsonObject();
                PackSpec.keys(sampler,read.getKey(),"binding","after","onSkip");
                if (sampler.has("onSkip")) OnSkip.valueOf(sampler.get("onSkip").getAsString());
            }
        }
        var scene=PackSpec.JSON.fromJson(json,SceneSpec.class);
        if (scene.surfaces!=null) scene.tags=PackSpec.read(spec.root,scene.surfaces,Surfaces.class);
        for (var t:spec.data.textures) if (t.size().length==3) scene.volumes.add(t.binding());
        for (var image:spec.data.images) if (image.size.length==3) {
            scene.volumes.add(image.sampled>=0?image.sampled:image.binding);
            if (image.previous>=0) scene.volumes.add(image.previous);
        }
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
            var samplers=p.samplers==null ? Map.<String,Sampler>of() : Map.copyOf(p.samplers);
            for (var name:samplers.keySet()) {
                if (!name.matches("[a-zA-Z_][a-zA-Z0-9_]*") || name.equals("SceneParameters") || samplers.get(name).binding==null)
                    throw new IOException("Invalid sampler in "+stage+": "+name);
            }
            scene.sources.put(stage,new Program(java.nio.file.Files.readString(spec.file("programs/"+p.vertex)),
                    java.nio.file.Files.readString(spec.file("programs/"+p.fragment)),
                    java.util.List.copyOf(attributes),samplers,p.targets==null?NONE:p.targets));
        }
        scene.validateTargets();
        if ((scene.shadow!=null)!=scene.sources.containsKey(Stage.shadow))
            throw new IOException("Declare shadow projection and shadow program together");
        return scene;
    }
}
