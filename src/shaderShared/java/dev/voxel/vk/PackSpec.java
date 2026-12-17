package dev.voxel.vk;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Shared format reader for the client and offline compiler. All paths are pack-relative. */
public final class PackSpec {
    public static final String DIRECTORY = "kavora";
    public static final String MANIFEST = "pack.json";
    private static final Gson JSON = new Gson();
    public enum Input {
        color, depth, camera, opaqueDepth, opaqueColor, forwardColor, forwardDepth, atlas, solid, translucent,
        labIndex, labSolid, labTranslucent, actorDepth, voxels, blockModels, voxelIndex, areaSources,
        emitterBricks, precipitation, distant, models, lights,
        rasterColor, rasterDepth, acceleration, geometry, hdr, frameDepth, motion, reactive
    }
    public record BlockRule(String[] blocks, Map<String,String> state, int id, String emissionColor,
                            Float emissionPower, Float transmission) {
        private void validate() throws IOException {
            if (blocks==null || blocks.length==0 || id<0
                    || emissionPower!=null && !(Float.isFinite(emissionPower) && emissionPower>=0)
                    || transmission!=null && !(transmission>=0 && transmission<=1)
                    || emissionColor!=null && !emissionColor.matches("#[a-fA-F0-9]{6}"))
                throw new IOException("Invalid material for block group " + id);
            for (String name:blocks) if (name==null || !name.matches("#?([a-z0-9_.-]+:)?[a-z0-9_./-]+"))
                throw new IOException("Invalid block selector " + name);
            if (state!=null && state.containsValue(null)) throw new IOException("Missing state value in group " + id);
        }
    }
    public record Option(String key, String page, int initial, int min, int max, int step,
                         String unit, String[] labels, String enabled, String capability,
                         boolean deferred, boolean preserveHistory) {}
    public record Preset(String name, Map<String,Integer> values) {}
    public static final class Controls {
        public Option[] options = {};
        public Preset[] presets = {};
    }
    public static final class Frame {
        public String sun = "sunAngle", trace = "0", particles = "0", wetness = "rain", flags = "0";
        public String[] parameters = {};
        public Map<String,String> variables = Map.of();
        public Map<String,String> dispatch = Map.of();
        public Map<String,String> state = Map.of();
    }
    static final class Image {
        int binding = -1, sampled = -1, previous = -1;
        String format, sampler = "linear", when = "1";
        String[] size = {"w","h"};
        boolean samplePrevious, resolved;
    }
    record Texture(int binding, String file, String format, int[] size, int layers, int levels, String sampler, String requires) {}
    record Buffer(int binding, int bytes, String file) {}
    record Raster(String vertex, String fragment) {}
    record Space(String[] size, int mode, String clear) {}
    record Batch(String program, int input, int arena, String when, Map<String,Space> spaces) {}
    static final class Resources {
        Map<Input,Integer> inputs = Map.of();
        Image[] images = {};
        Texture[] textures = {};
        Buffer[] buffers = {};
        Raster raster;
        Batch batch;
        int output = -1;
    }

    public int api;
    public String id, name, exports = "COLOR";
    public boolean materials, replaceSky, replaceWater, replaceWeather;
    public String graph, resources, options, frame, prelude, blockMaterials;
    public transient BlockRule[] rules = {};
    public transient Path root;
    public transient Controls controls;
    public transient Frame params;
    transient Resources data;
    transient BatchProgram program;
    transient Pass[] steps;
    transient int bindings;
    private final transient Map<Integer,Integer> slots = new LinkedHashMap<>();

    public boolean reads(Input input) { return data.inputs.containsKey(input); }
    int binding(Input input) {
        var value=data.inputs.get(input);
        if (value == null) throw new IllegalArgumentException("Missing input " + input);
        return value;
    }
    public boolean forwardLayer() { return reads(Input.forwardColor) || reads(Input.forwardDepth); }
    public boolean voxels() { return reads(Input.voxels); }
    public boolean distant() { return reads(Input.distant) || reads(Input.models); }
    public boolean hasBatch() { return data.batch != null; }
    public int passCount() { return steps.length; }
    public static Path resolve(Path root,String file) throws IOException {
        if (file == null || !file.matches("[a-zA-Z0-9_][a-zA-Z0-9_./-]*") || file.contains(".."))
            throw new IOException("Invalid pack path " + file);
        var p = root.resolve(file);
        if (!p.toRealPath().startsWith(root.toRealPath())) throw new IOException("Path outside shader pack " + file);
        return p;
    }
    public Path file(String path) throws IOException { return resolve(root,path); }
    static <T> T read(Path root,String file,Class<T> type) throws IOException {
        try (var reader=Files.newBufferedReader(resolve(root,file))) {
            return Objects.requireNonNull(JSON.fromJson(reader,type),file);
        }
    }
    public static PackSpec open(Path root) throws IOException {
        var spec=manifest(root);
        if (spec.hasBatch()) spec.program=read(root,spec.data.batch.program,BatchProgram.class);
        return spec;
    }
    public static PackSpec header(Path root) throws IOException {
        var spec=read(root,MANIFEST,PackSpec.class);
        spec.root=root;
        if (spec.api!=3 || spec.id==null || !spec.id.matches("[a-z0-9_-]+") || spec.name==null || spec.name.isBlank())
            throw new IOException("Unsupported shader pack manifest");
        return spec;
    }
    static PackSpec manifest(Path root) throws IOException {
        var spec=header(root);
        spec.steps=read(root,spec.graph,Pass[].class);
        spec.data=read(root,spec.resources,Resources.class);
        spec.controls=spec.options==null ? new Controls() : read(root,spec.options,Controls.class);
        spec.params=spec.frame==null ? new Frame() : read(root,spec.frame,Frame.class);
        if (spec.blockMaterials!=null) spec.rules=read(root,spec.blockMaterials,BlockRule[].class);
        for (BlockRule rule:spec.rules) rule.validate();
        spec.validate();
        return spec;
    }

    enum Port { sampler, storage, uniform, buffer, acceleration }
    private final transient Map<Integer,Port> ports=new HashMap<>();
    Port port(int binding) { return ports.get(binding); }

    private void add(int binding,Port port) {
        if (binding < 0 || slots.putIfAbsent(binding,slots.size()) != null) throw new IllegalArgumentException("Invalid or duplicate binding " + binding);
        bindings=slots.size();
        ports.put(binding,port);
    }
    int slot(int binding) {
        var index=slots.get(binding);
        if (index==null) throw new IllegalArgumentException("Undeclared binding " + binding);
        return index;
    }
    void eachBinding(java.util.function.BiConsumer<Integer,Integer> action) { slots.forEach(action); }
    int slot(Input input) { return slot(binding(input)); }
    private void validate() throws IOException {
        var names=new HashSet<String>();
        for (int i=0;i<steps.length;i++) {
            var p=steps[i];
            if (!p.name.matches("[a-zA-Z0-9_]+") || !names.add(p.name) || p.kind==null || p.requires==null)
                throw new IOException("Invalid pass " + p.name);
            p.index=i;
            if ((p.kind==Pass.Kind.compute || p.kind==Pass.Kind.reconstruct) != (p.shader!=null)
                    || p.groups.length<1 || p.groups.length>3) throw new IOException("Invalid kernel " + p.name);
            if (p.kind==Pass.Kind.raster && data.raster==null) throw new IOException("Missing raster shaders");
            if ((p.workspace!=null || p.kind==Pass.Kind.batch) &&
                    (data.batch==null || !data.batch.spaces.containsKey(p.workspace))) throw new IOException("Unknown workspace in " + p);
            if (p.kind==Pass.Kind.acceleration) { binding(Input.acceleration); binding(Input.geometry); }
        }
        if (forwardLayer() && (!materials || !reads(Input.forwardColor)))
            throw new IOException("Forward capture requires materials and a forwardColor input");
        data.inputs.forEach((input,slot) -> add(slot,switch(input) {
            case acceleration -> Port.acceleration;
            case camera -> Port.uniform;
            case voxels, blockModels, voxelIndex, areaSources, emitterBricks, precipitation, distant, models, lights, geometry -> Port.buffer;
            case hdr, frameDepth, motion, reactive -> Port.storage;
            default -> Port.sampler;
        }));
        for (var t:data.textures) add(t.binding,Port.sampler);
        for (var b:data.buffers) add(b.binding,Port.buffer);
        if (data.batch!=null) {
            add(data.batch.arena,Port.buffer);
            add(data.batch.input,Port.buffer);
            for(var space:data.batch.spaces.values()) if (space.size.length!=2) throw new IOException("Invalid batch size");
        }
        boolean output=false;
        int resolved=0;
        for (var t:data.images) {
            add(t.binding,Port.storage);
            if (t.sampled>=0) add(t.sampled,Port.sampler);
            if (t.previous>=0) add(t.previous,t.samplePrevious?Port.sampler:Port.storage);
            if (t.resolved) {
                if (t.sampled<0 || !"rgba16f".equals(t.format)) throw new IOException("Expected sampled HDR history");
                resolved++;
            }
            if (t.size.length<2 || t.size.length>3) throw new IOException("Invalid size for " + t.binding);
            if (t.binding==data.output) output=true;
        }
        boolean hdr="TEMPORAL_HDR".equals(exports);
        if (!hdr && !"MOTION_DEPTH".equals(exports) && !"COLOR".equals(exports)) throw new IOException("Unknown export contract");
        if (!"COLOR".equals(exports)) { binding(Input.frameDepth); binding(Input.motion); }
        if (hdr) { binding(Input.hdr); binding(Input.reactive); }
        long boundaries=Arrays.stream(steps).filter(p->p.kind==Pass.Kind.reconstruct).count();
        if (resolved!=(hdr?1:0) || boundaries!=resolved) throw new IOException("Invalid reconstruction boundary");
        if (!output || steps.length==0) throw new IOException("Missing output or graph");
        if (data.raster!=null) {
            binding(Input.camera); binding(Input.atlas); binding(Input.models); binding(Input.labIndex);
            binding(Input.rasterColor); binding(Input.rasterDepth);
        }
    }
}
