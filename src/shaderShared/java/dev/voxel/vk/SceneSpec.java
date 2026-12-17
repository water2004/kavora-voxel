package dev.voxel.vk;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

/** Programs consume the vertex stream of the original game draw. */
public final class SceneSpec {
    public enum Stage { terrain, actor, shadow, hand }
    public record Program(String vertex,String fragment) {}
    public record Rule(String[] select,int value,int group) {}
    public static final class Surfaces {
        public Rule[] blocks={}, materials={}, sprites={};
        public int[] keepBlock={}, translucentCasters={};
        public int defaultValue;

        private static int tag(int value) throws IOException {
            // Sodium CompactChunkVertex reserves three of the eight material bits.
            if ((value&~31)!=0) throw new IOException("Compact terrain tag outside 0..31: "+value);
            return value;
        }

        void validate() throws IOException {
            tag(defaultValue);
            for (int value:keepBlock) tag(value);
            for (int value:translucentCasters) tag(value);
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

    private String surfaces;
    public transient Surfaces tags=new Surfaces();
    private Map<String,Program> programs=Map.of();
    private final transient Map<Stage,Program> sources=new EnumMap<>(Stage.class);

    public Program program(Stage stage) { return sources.get(stage); }

    static SceneSpec open(PackSpec spec) throws IOException {
        var scene=PackSpec.read(spec.root,spec.scene,SceneSpec.class);
        if (scene.surfaces!=null) scene.tags=PackSpec.read(spec.root,scene.surfaces,Surfaces.class);
        scene.tags.validate();
        var reader=new ShaderSources(spec,null);
        for (var entry:scene.programs.entrySet()) {
            Stage stage=Stage.valueOf(entry.getKey());
            var p=entry.getValue();
            scene.sources.put(stage,new Program(reader.scene(p.vertex),reader.scene(p.fragment)));
        }
        if (!scene.sources.containsKey(Stage.terrain))
            throw new IOException("Terrain capture requires a terrain program");
        if (scene.sources.containsKey(Stage.shadow) && !scene.sources.containsKey(Stage.actor))
            throw new IOException("Shadow replay requires actor capture");
        return scene;
    }
}
