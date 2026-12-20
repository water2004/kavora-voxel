package dev.voxel.vk;

import com.google.gson.Gson;
import dev.voxel.frame.HostSpec;
import dev.voxel.frame.HostSpec.Effect;
import dev.voxel.frame.HostSpec.Terrain;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Fixed world and scene contract shared by the asset compiler and renderer. */
public final class RenderLayout {
    static final Gson JSON = new Gson();
    enum Missing { required, zero }
    record Import(String source,int binding,Missing missing) {}
    public enum Unit {
        TOGGLE(1), NUMBER(1), PX(1), PCT(100), EV(10), SECONDS(10), BLOCKS(1);
        private final int divisor;
        Unit(int divisor) { this.divisor=divisor; }
        public double value(double stored) { return stored/divisor; }
    }
    public record Option(String key, int initial, int min, int max, int step, int[] choices,
                         Unit unit, String[] labels, String enabled, String capability,
                         boolean deferred, boolean preserveHistory) {
        public Option {
            if (unit == null) unit = Unit.NUMBER;
            if (choices != null) {
                if (choices.length < 2 || Arrays.stream(choices).distinct().count() != choices.length)
                    throw new IllegalArgumentException("Invalid choices for " + key);
                min = Arrays.stream(choices).min().orElseThrow();
                max = Arrays.stream(choices).max().orElseThrow();
            } else if (min >= max || step <= 0 || ((long)max-min)%step != 0) {
                throw new IllegalArgumentException("Invalid range for " + key);
            }
            if (unit==Unit.TOGGLE && (min!=0 || max!=1 || choices!=null)
                    || labels!=null && labels.length!=(choices!=null ? choices.length : (long)max-min+1))
                throw new IllegalArgumentException("Invalid control for " + key);
        }
        public int indexOf(int value) {
            if (choices==null) return value-min;
            for (int i=0;i<choices.length;i++) if (choices[i]==value) return i;
            return -1;
        }
        public boolean accepts(int value) {
            return choices!=null ? indexOf(value)>=0 : value>=min && value<=max;
        }
    }
    public record Preset(String name, Map<String,Integer> values) {}
    /** A row group contains either links to subpages or local controls. */
    public record MenuGroup(String title,List<String> pages,List<String> options) {}
    public static final class Controls {
        public Option[] options = {};
        public Preset[] presets = {};
        public Map<String,List<MenuGroup>> pages = Map.of();

        private void validate() throws IOException {
            var byKey = new LinkedHashMap<String,Option>();
            var visible = new HashSet<String>();
            for (var option : options) {
                if (!option.key.matches("[a-z][a-z0-9_]*") || !option.accepts(option.initial) || byKey.putIfAbsent(option.key,option)!=null)
                    throw new IOException("Invalid or duplicate option " + option.key);
            }
            // A profile must replace exactly the same quality axes in either direction.
            for (var preset : presets) if (!preset.values.keySet().equals(presets[0].values.keySet()))
                throw new IOException("Inconsistent profile " + preset.name);
            for (var preset : presets) for (var e : preset.values.entrySet()) {
                var option = byKey.get(e.getKey());
                if (option==null || !option.accepts(e.getValue())) throw new IOException("Invalid preset " + preset.name);
            }
            var seen = new HashSet<String>();
            var pending = new ArrayDeque<String>();
            pending.add("root");
            while (!pending.isEmpty()) {
                String name = pending.remove();
                var page = pages.get(name);
                if (page==null || page.isEmpty() || !seen.add(name))
                    throw new IOException("Missing, empty or repeated menu page " + name);
                for (var group : page) {
                    if ((group.pages==null)==(group.options==null))
                        throw new IOException("Expected links or options in " + name);
                    var items = group.pages!=null ? group.pages : group.options;
                    if (items.isEmpty()) throw new IOException("Empty menu group in " + name);
                    if (group.pages!=null) pending.addAll(group.pages);
                    else for (var key : group.options)
                        if (!byKey.containsKey(key) || !visible.add(key))
                            throw new IOException("Unknown or repeated option " + key + " in " + name);
                }
            }
            if (seen.size()!=pages.size()) throw new IOException("Unreachable menu pages");
            if (!visible.equals(byKey.keySet())) throw new IOException("Unreachable quality controls");
        }
    }
    enum Usage { storage, sampled, color, depth }
    enum Format {
        r8(1), rg8(2), rgba8(4), rg16(4), rgba16(8), r16f(2), rg16f(4), rgba16f(8), r32f(4), rgba32f(16),
        r32ui(4,false,true), rg32ui(8,false,true), rgba16ui(8,false,true), rgba32ui(16,false,true),
        depth32f(4,true,false), depth16(2,true,false);
        final int bytes;
        final boolean depth,integer;
        Format(int bytes) { this(bytes,false,false); }
        Format(int bytes,boolean depth,boolean integer) {
            this.bytes=bytes; this.depth=depth; this.integer=integer;
        }
    }
    static final class Image {
        int binding = -1, sampled = -1, previous = -1;
        Format format;
        EnumSet<Usage> usage;
        String sampler="linear", when="1";
        String[] size = {"w","h"};
        boolean samplePrevious;
        // An attachment-only image reserves its name, without a descriptor.
        Port port() {
            if (usage.contains(Usage.storage)) return Port.storage;
            return usage.contains(Usage.sampled) ? Port.sampler : null;
        }
        Port historyPort() { return samplePrevious?Port.sampler:port(); }
        void validate() throws IOException {
            if (format==null || usage==null || usage.isEmpty() || size.length<2 || size.length>3)
                throw new IOException("Invalid format, size or usage for image "+binding);
            boolean storage=usage.contains(Usage.storage), sampledView=usage.contains(Usage.sampled);
            if ((port()==null && previous>=0) || (sampled>=0)!=(storage && sampledView) ||
                    (samplePrevious && (!sampledView || previous<0)))
                throw new IOException("View bindings do not match declared usage for image "+binding);
            boolean color=usage.contains(Usage.color), depth=usage.contains(Usage.depth);
            if (!storage && !sampledView && !depth && !color)
                throw new IOException("Image "+binding+" needs a view usage");
            if (format.depth && (storage || color) || depth && !format.depth || (color || depth) && size.length!=2)
                throw new IOException("Incompatible attachment, storage or dimension for image "+binding);
        }
        String publish, valid;
    }
    record Texture(int binding, String file, String format, int[] size, int layers, int levels, String sampler, String[] requires) {}
    record Buffer(int binding,String bytes,String file) {}
    record Space(String[] size, int mode, String clear) {}
    record Batch(String program, int input, int arena, String when, Map<String,Space> spaces) {}
    static final class Resources {
        Map<String,Import> imports = Map.of();
        Image[] images = {};
        Texture[] textures = {};
        Buffer[] buffers = {};
        Image image(int binding) {
            for(var image:images) if (image.binding==binding) return image;
            throw new IllegalArgumentException("Unknown target "+binding);
        }
        Batch batch;
        Presentation presentation;
    }

    public final String id="kavora-voxel", name="Kavora Voxel";
    public final HostSpec host=new HostSpec(EnumSet.allOf(Effect.class),Terrain.RENDER_DISTANCE);
    public final String[] modelTextures={"Sampler0"};
    public final WorldGrid sections=new WorldGrid(8,4,8), region=new WorldGrid(32,16,32);
    public final double actorRadius=24;
    public record BiomeRule(String[] match,Boolean precipitation,int value) {}
    public BiomeRule[] biomes;
    public final float[][] jitter = {
        { .0625f,-.1875f}, {-.3125f, .3125f}, { .3125f, .0625f}, {-.1875f,-.3125f},
        { .1875f, .4375f}, {-.4375f,-.0625f}, { .4375f,-.4375f}, {-.0625f, .1875f}
    };
    public SceneSpec capture;
    public MaterialSpec materials = new MaterialSpec();
    public Path root;
    public Controls controls;
    Resources data;
    BatchProgram program;
    Pass[] steps;
    TrianglePlan triangles;
    public boolean terrainRays() { return triangles!=null; }
    int bindings;
    private final Map<Integer,Integer> slots = new LinkedHashMap<>();

    final Map<Input,Integer> imports = new LinkedHashMap<>();
    public boolean reads(Input input) { return imports.containsKey(input); }
    int binding(Input input) {
        var value=imports.get(input);
        if (value == null) throw new IllegalArgumentException("Missing input " + input);
        return value;
    }
    public boolean owns(Effect effect) { return host.owns().contains(effect); }
    public boolean capturesHand() {
        return owns(Effect.HAND) || reads(Input.handColor) || reads(Input.handDepth)
                || capture!=null && capture.targets(SceneSpec.Stage.hand).length!=0;
    }
    public boolean voxels() { return reads(Input.cells); }
    public boolean distant() { return reads(Input.distant) || reads(Input.models); }
    public boolean hasBatch() { return data.batch != null; }
    public int passCount() { return steps.length; }
    public Path file(String path) { return root.resolve(path); }
    static <T> T read(Path root,String file,Class<T> type) throws IOException {
        try (var reader=Files.newBufferedReader(root.resolve(file))) {
            return Objects.requireNonNull(JSON.fromJson(reader,type),file);
        }
    }
    public static RenderLayout open(Path root) throws IOException {
        var spec=layout(root);
        if (spec.hasBatch()) spec.program=read(root,spec.data.batch.program,BatchProgram.class);
        return spec;
    }

    static RenderLayout layout(Path root) throws IOException {
        var spec=new RenderLayout();
        spec.root=root;
        spec.data=read(root,"graph/resources.json",Resources.class);
        spec.controls=read(root,"graph/options.json",Controls.class);
        spec.controls.validate();
        spec.capture=SceneSpec.open(spec);
        spec.biomes=read(root,"graph/biomes.json",BiomeRule[].class);
        spec.materials=read(root,"graph/materials.json",MaterialSpec.class);
        spec.materials.validate();
        spec.steps=read(root,"graph/passes.json",Pass[].class);
        spec.validate();
        return spec;
    }

    public enum Port { sampler, storage, uniform, buffer, acceleration }
    private final Map<Integer,Port> ports=new HashMap<>();
    Port port(int binding) { return ports.get(binding); }
    int samplerCount() { return java.util.Collections.frequency(ports.values(),Port.sampler); }

    private void add(int binding,Port port) {
        if (binding<0 || ports.containsKey(binding)) throw new IllegalArgumentException("Invalid or duplicate binding " + binding);
        ports.put(binding,port);
        if (port!=null) slots.put(binding,bindings++);
    }
    int slot(int binding) {
        var index=slots.get(binding);
        if (index==null) throw new IllegalArgumentException("Undeclared binding " + binding);
        return index;
    }
    void eachBinding(java.util.function.BiConsumer<Integer,Integer> action) { slots.forEach(action); }
    String source(int binding) {
        for (var input:imports.entrySet()) if (input.getValue()==binding) return input.getKey().path();
        return "";
    }
    int slot(Input input) { return slot(binding(input)); }
    private void validate() throws IOException {
        for (float[] sample:jitter)
            if (sample==null || sample.length!=2 || !Float.isFinite(sample[0]) || !Float.isFinite(sample[1]))
                throw new IOException("Jitter samples must be finite pixel pairs");
        for (var entry:data.imports.entrySet()) {
            String alias=entry.getKey();
            if (!alias.matches("[a-z][a-zA-Z0-9]*")) throw new IOException("Invalid import name "+alias);
            var value=entry.getValue();
            var input=Input.resolve(value.source,capture);
            if (imports.putIfAbsent(input,value.binding)!=null) throw new IOException("Repeated import "+value.source);
            if (value.missing!=null && !input.captured())
                throw new IOException("Missing policy on non-image "+alias);
            add(value.binding,input.port());
        }
        binding(Input.actors);
        binding(Input.cells);
        binding(Input.region);
        binding(Input.parameters);
        for (var rule:biomes) {
            if (rule.match==null || (rule.match.length==0 && rule.precipitation==null))
                throw new IOException("Missing biome selector");
            for (String key:rule.match) if (!key.matches("#?([a-z0-9_.-]+:)?[a-z0-9_./-]+"))
                throw new IOException("Invalid biome selector "+key);
        }
        if (reads(Input.blockGeometry) && !reads(Input.states))
            throw new IOException("world.geometry requires the ranges in world.states");
        for (var image:data.images) image.validate();
        var names=new HashSet<String>();
        for (int i=0;i<steps.length;i++) {
            var p=steps[i];
            if (!p.name.matches("[a-zA-Z0-9_]+") || !names.add(p.name) || p.kind==null || p.requires==null)
                throw new IOException("Invalid pass " + p.name);
            p.index=i;
            p.validate(data);
            if ((p.workspace!=null || p.kind==Pass.Kind.batch) &&
                    (data.batch==null || !data.batch.spaces.containsKey(p.workspace))) throw new IOException("Unknown workspace in " + p);
            if (p.kind==Pass.Kind.acceleration) {
                binding(Input.acceleration);
                if (triangles!=null || p.triangles==null) throw new IOException("Missing or repeated terrain build");
                p.triangles.validate();
                triangles=p.triangles;
            } else if (p.triangles!=null) {
                throw new IOException("Geometry sources require an acceleration pass");
            }
        }
        if (reads(Input.raySections) && triangles==null)
            throw new IOException("ray.sections requires terrain triangles");
        if (reads(Input.acceleration) && triangles==null)
            throw new IOException("ray.scene requires an acceleration pass");
        for (var t:data.textures) add(t.binding,Port.sampler);
        for (var b:data.buffers) {
            if (b.bytes==null || b.bytes.isBlank()) throw new IOException("Missing buffer size at " + b.binding);
            add(b.binding,Port.buffer);
        }
        if (data.batch!=null) {
            add(data.batch.arena,Port.buffer);
            add(data.batch.input,Port.buffer);
            for(var space:data.batch.spaces.values()) if (space.size.length!=2) throw new IOException("Invalid batch size");
        }
        for (var t:data.images) {
            add(t.binding,t.port());
            if (t.sampled>=0) add(t.sampled,Port.sampler);
            if ((t.previous>=0)!=(t.publish!=null) || t.publish!=null && !names.contains(t.publish))
                throw new IOException("History "+t.binding+" must name its commit pass in publish");
            if (t.valid!=null && t.previous<0) throw new IOException("History validity requires previous at "+t.binding);
            if (t.previous>=0) add(t.previous,t.historyPort());
        }
        data.presentation.validate(this);
        if (steps.length==0) throw new IOException("Empty frame graph");
    }
}
