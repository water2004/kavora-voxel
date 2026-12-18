package dev.kavora.shaders.vk;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kavora.shaders.shader.spi.HostSpec;
import dev.kavora.shaders.shader.spi.HostSpec.Effect;
import dev.kavora.shaders.shader.spi.HostSpec.Terrain;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Shared format reader for the client and offline compiler. All paths are pack-relative. */
public final class PackSpec {
    public static final int API = 8;
    public static final String DIRECTORY = "kavora";
    public static final String MANIFEST = "pack.json";
    static final Gson JSON = new Gson();
    enum Missing { required, zero }
    record Import(String source,int binding,boolean vertex,Missing missing,String valid) {}
    public record Option(String key, int initial, int min, int max, int step, int[] choices,
                         String unit, String[] labels, String enabled, String capability,
                         boolean deferred, boolean preserveHistory) {
        public Option {
            if (unit == null) unit = "NUMBER";
            if (choices != null) {
                if (choices.length < 2 || Arrays.stream(choices).distinct().count() != choices.length)
                    throw new IllegalArgumentException("Invalid choices for " + key);
                min = Arrays.stream(choices).min().orElseThrow();
                max = Arrays.stream(choices).max().orElseThrow();
            } else if (min >= max || step <= 0 || ((long)max-min)%step != 0) {
                throw new IllegalArgumentException("Invalid range for " + key);
            }
            if ("TOGGLE".equals(unit) && (min!=0 || max!=1 || choices!=null)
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
    public record MenuItem(String option,String page,boolean presets) {}
    public record MenuPage(int columns,List<MenuItem> items) {}
    public static final class Controls {
        public Option[] options = {};
        public Preset[] presets = {};
        public Map<String,MenuPage> pages = Map.of();

        private void validate() throws IOException {
            var byKey = new LinkedHashMap<String,Option>();
            for (var option : options) {
                if (!option.accepts(option.initial) || byKey.putIfAbsent(option.key,option)!=null)
                    throw new IOException("Invalid or duplicate option " + option.key);
            }
            for (var preset : presets) for (var e : preset.values.entrySet()) {
                var option = byKey.get(e.getKey());
                if (option==null || !option.accepts(e.getValue())) throw new IOException("Invalid preset " + preset.name);
            }
            if (pages.isEmpty()) {
                var items = new ArrayList<MenuItem>();
                if (presets.length>0) items.add(new MenuItem(null,null,true));
                byKey.keySet().forEach(key -> items.add(new MenuItem(key,null,false)));
                pages = Map.of("root",new MenuPage(2,items));
            }
            var seen = new HashSet<String>();
            var pending = new ArrayDeque<String>();
            pending.add("root");
            while (!pending.isEmpty()) {
                String name = pending.remove();
                var page = pages.get(name);
                if (page==null || page.columns<1 || !seen.add(name))
                    throw new IOException("Missing, invalid or repeated menu page " + name);
                for (var item : page.items) {
                    // An empty object reserves one cell.
                    if ((item.option!=null && (!byKey.containsKey(item.option) || item.page!=null || item.presets))
                            || (item.presets && (item.page!=null || presets.length==0)))
                        throw new IOException("Invalid menu item in " + name);
                    if (item.page!=null) pending.add(item.page);
                }
            }
            if (seen.size()!=pages.size()) throw new IOException("Unreachable menu pages");
        }
    }
    public static final class Frame {
        public Map<String,String> queries = Map.of(), device = Map.of();
        public Map<String,String> state = Map.of(), shared = Map.of(), variables = Map.of();
        public String[] sceneParameters = {}, parameters = {};
    }
    enum Usage { storage, sampled, color, depth, transferSrc, transferDst }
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
    record Buffer(int binding,String bytes,String file,boolean vertex) {}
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

    public int api;
    public String id, name;
    public transient HostSpec host;
    public String scene;
    public String[] modelTextures={};
    public WorldGrid sections,region;
    public double actorRadius;
    public record BiomeRule(String[] match,Boolean precipitation,int value) {}
    public BiomeRule[] biomes={};
    public float[][] jitter = {};
    public transient SceneSpec capture;
    public String graph, resources, options, frame, prelude, blockMaterials;
    public transient MaterialSpec materials = new MaterialSpec();
    public transient Path root;
    public transient Controls controls;
    public transient Frame params;
    transient Resources data;
    transient BatchProgram program;
    transient Pass[] steps;
    transient SceneSchedule schedule;
    transient TrianglePlan triangles;
    transient PrimitivePlan primitives;
    public boolean terrainRays() { return triangles!=null; }
    transient int bindings;
    private final transient Map<Integer,Integer> slots = new LinkedHashMap<>();

    final transient Map<Input,Integer> imports = new LinkedHashMap<>();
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
    static <T> T readObject(Path root,String file,Class<T> type,String... allowed) throws IOException {
        var object=read(root,file,JsonObject.class);
        keys(object,file,allowed);
        return JSON.fromJson(object,type);
    }

    static void keys(JsonObject object,String path,String... allowed) throws IOException {
        var known=Set.of(allowed);
        for (var key:object.keySet()) if (!known.contains(key))
            throw new IOException("Unknown "+path+" field: "+key);
    }

    private static Resources resources(Path root,String file) throws IOException {
        var json=read(root,file,JsonObject.class);
        keys(json,file,"imports","images","textures","buffers","batch","presentation");
        if (!json.has("presentation")) throw new IOException("Missing presentation in "+file);
        var present=json.getAsJsonObject("presentation");
        keys(present,"presentation","color","foreground","resolve");
        if (present.has("resolve")) keys(present.getAsJsonObject("resolve"),"presentation.resolve","pass","target");
        if (json.has("images")) for (var image:json.getAsJsonArray("images"))
            keys(image.getAsJsonObject(),"image","binding","format","usage","size","when","sampler","sampled",
                    "previous","publish","samplePrevious","valid");
        if (json.has("imports")) for (var entry:json.getAsJsonObject("imports").entrySet())
            keys(entry.getValue().getAsJsonObject(),entry.getKey(),"source","binding","vertex","valid","missing");
        return JSON.fromJson(json,Resources.class);
    }
    public boolean interpolation() { return reads(Input.motion); }
    public boolean reconstruction() { return data.presentation.resolve()!=null; }

    private static HostSpec host(JsonObject manifest) throws IOException {
        if (!manifest.has("host")) return HostSpec.VANILLA;
        if (!manifest.get("host").isJsonObject()) throw new IOException("host must be an object");
        var host=manifest.getAsJsonObject("host");
        keys(host,"host","owns","visibility");
        var owns=EnumSet.noneOf(Effect.class);
        if (host.has("owns") && !host.get("owns").isJsonArray()) throw new IOException("host.owns must be an array");
        if (host.has("owns")) for (var entry:host.getAsJsonArray("owns")) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString())
                throw new IOException("host.owns expects effect identifiers");
            String id=entry.getAsString();
            var effect=Arrays.stream(Effect.values()).filter(e -> e.id.equals(id)).findFirst()
                    .orElseThrow(() -> new IOException("Unknown host effect: "+id));
            if (!owns.add(effect)) throw new IOException("Repeated host effect: "+id);
        }
        var terrain=Terrain.VANILLA;
        if (host.has("visibility")) {
            if (!host.get("visibility").isJsonObject()) throw new IOException("host.visibility must be an object");
            var visibility=host.getAsJsonObject("visibility");
            keys(visibility,"host.visibility","terrain");
            if (visibility.has("terrain") && !visibility.get("terrain").isJsonPrimitive())
                throw new IOException("host.visibility.terrain must be a policy name");
            if (visibility.has("terrain")) terrain=switch (visibility.get("terrain").getAsString()) {
                case "vanilla" -> Terrain.VANILLA;
                case "render_distance" -> Terrain.RENDER_DISTANCE;
                default -> throw new IOException("Unknown host.visibility.terrain: "+visibility.get("terrain"));
            };
        }
        return new HostSpec(owns,terrain);
    }
    public static PackSpec header(Path root) throws IOException {
        var manifest=read(root,MANIFEST,JsonObject.class);
        var spec=JSON.fromJson(manifest,PackSpec.class);
        spec.root=root;
        if (spec.api!=API) throw new IOException("Expected shader pack API "+API+", got "+spec.api);
        keys(manifest,MANIFEST,"api","id","name","host","scene","modelTextures","sections","region",
                "actorRadius","biomes","jitter","graph","resources","options","frame","prelude","blockMaterials");
        spec.host=host(manifest);
        if (spec.id==null || !spec.id.matches("[a-z0-9_-]+") || spec.name==null || spec.name.isBlank())
            throw new IOException("Unsupported shader pack manifest");
        return spec;
    }
    static PackSpec manifest(Path root) throws IOException {
        var spec=header(root);
        spec.data=resources(root,spec.resources);
        spec.controls=spec.options==null ? new Controls() : read(root,spec.options,Controls.class);
        spec.controls.validate();
        if (spec.scene!=null) spec.capture=SceneSpec.open(spec);
        spec.params=spec.frame==null ? new Frame() : readObject(root,spec.frame,Frame.class,
                "queries","device","state","shared","sceneParameters","variables","parameters");
        if (spec.blockMaterials!=null) spec.materials=read(root,spec.blockMaterials,MaterialSpec.class);
        spec.materials.validate();
        var graph=read(root,spec.graph,com.google.gson.JsonArray.class);
        var passes=new ArrayList<Pass>();
        var draws=new LinkedHashMap<SceneSpec.Stage,Integer>();
        for (var node:graph) {
            var step=node.getAsJsonObject();
            if (step.has("scene")) {
                keys(step,spec.graph,"scene");
                var stage=SceneSpec.Stage.valueOf(step.get("scene").getAsString());
                if (draws.put(stage,passes.size())!=null) throw new IOException("Repeated scene draw "+stage);
            } else {
                keys(step,spec.graph,"name","kind","program","copy","work","push","requires","defines","extensions",
                        "when","checkpoint","changes","once","triangles","primitives","workspace","store","captureWhen");
                passes.add(JSON.fromJson(node,Pass.class));
            }
        }
        spec.steps=passes.toArray(Pass[]::new);
        spec.validate(draws);
        return spec;
    }

    public enum Port { sampler, storage, uniform, buffer, acceleration }
    private final transient Map<Integer,Port> ports=new HashMap<>();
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
    private void validate(Map<SceneSpec.Stage,Integer> draws) throws IOException {
        for (float[] sample:jitter)
            if (sample==null || sample.length!=2 || !Float.isFinite(sample[0]) || !Float.isFinite(sample[1]))
                throw new IOException("Jitter samples must be finite pixel pairs");
        for (var entry:data.imports.entrySet()) {
            String alias=entry.getKey();
            if (!alias.matches("[a-z][a-zA-Z0-9]*")) throw new IOException("Invalid import name "+alias);
            var value=entry.getValue();
            var input=Input.resolve(value.source,capture);
            if (imports.putIfAbsent(input,value.binding)!=null) throw new IOException("Repeated import "+value.source);
            if (value.vertex && input.port()!=Port.buffer)
                throw new IOException("Only buffer imports can be vertex streams: "+alias);
            if ((value.missing!=null || value.valid!=null) && !input.captured())
                throw new IOException("Only captured images have a missing policy: "+alias);
            if (value.valid!=null && capture!=null && capture.producer(input).scheduled)
                throw new IOException("A frame parameter cannot depend on a scheduled draw: "+alias);
            add(value.binding,input.port());
        }
        if (!Double.isFinite(actorRadius) || actorRadius<0 || (actorRadius!=0 && !reads(Input.actors)))
            throw new IOException("actorRadius requires scene.actors and a nonnegative finite distance");
        if (modelTextures.length!=0) {
            if (!reads(Input.actors) && !reads(Input.hands))
                throw new IOException("Model textures require scene.actors or scene.hands");
            var namesUsed=new java.util.HashSet<String>();
            for (String name:modelTextures)
                if (name==null || !name.matches("[a-zA-Z_][a-zA-Z0-9_]*") || !namesUsed.add(name))
                    throw new IOException("Unknown or duplicate model sampler "+name);
        }
        if (capture!=null) {
            for (var stage:java.util.List.of(SceneSpec.Stage.actor,SceneSpec.Stage.hand)) {
                var stream=stage==SceneSpec.Stage.actor?Input.actors:Input.hands;
                if (capture.attributes(stage).contains(SceneSpec.Attribute.ObjectRef) && !reads(stream))
                    throw new IOException(stage+" ObjectRef requires "+stream.path());
            }
        }
        if ((reads(Input.shadowView) || reads(Input.actorDepth)) && (capture==null || capture.shadow==null))
            throw new IOException("Shadow input requires a scene shadow projection");
        if ((reads(Input.opaqueDepth) || reads(Input.opaqueColor)) && capture==null)
            throw new IOException("Opaque layer inputs require scene capture");
        if (capturesHand() && capture==null) throw new IOException("Hand capture requires scene programs");
        if ((reads(Input.forwardColor) || reads(Input.forwardDepth)) && !owns(Effect.FORWARD))
            throw new IOException("Separate forward capture requires host ownership of layer.forward");
        if (owns(Effect.FORWARD) && capture==null) throw new IOException("layer.forward requires a scene");
        schedule=new SceneSchedule(this,draws);
        if (sections==null && (reads(Input.cells)
                || reads(Input.precipitation) || reads(Input.lights)))
            throw new IOException("Declare sections for a camera-relative world window");
        if (reads(Input.region)!=(region!=null) || (region!=null && !reads(Input.states)))
            throw new IOException("world.region requires region dimensions and world.states");
        for (var rule:biomes) {
            if (rule.match==null || (rule.match.length==0 && rule.precipitation==null))
                throw new IOException("Missing biome selector");
            for (String key:rule.match) if (!key.matches("#?([a-z0-9_.-]+:)?[a-z0-9_./-]+"))
                throw new IOException("Invalid biome selector "+key);
        }
        if (reads(Input.blockGeometry) && !reads(Input.states))
            throw new IOException("world.geometry requires the ranges in world.states");
        if ((params.sceneParameters.length&3)!=0 || (params.sceneParameters.length!=0 && capture==null)
                || (reads(Input.sceneParameters) && params.sceneParameters.length==0))
            throw new IOException("sceneParameters requires scene programs and complete vec4 groups");
        if (reads(Input.parameters)!=(params.parameters.length>0) || (params.parameters.length&3)!=0)
            throw new IOException("Bind pack.parameters for nonempty vec4 parameters");
        for (var image:data.images) image.validate();
        var names=new HashSet<String>();
        for (int i=0;i<steps.length;i++) {
            var p=steps[i];
            if (!p.name.matches("[a-zA-Z0-9_]+") || !names.add(p.name) || p.kind==null || p.requires==null)
                throw new IOException("Invalid pass " + p.name);
            if (p.captureWhen!=null && p.kind!=Pass.Kind.acceleration)
                throw new IOException("captureWhen requires an acceleration source");
            p.index=i;
            p.validate(data);
            if ((p.workspace!=null || p.kind==Pass.Kind.batch) &&
                    (data.batch==null || !data.batch.spaces.containsKey(p.workspace))) throw new IOException("Unknown workspace in " + p);
            if (p.kind==Pass.Kind.acceleration) {
                binding(Input.acceleration);
                if (triangles!=null || primitives!=null || (p.triangles==null)==(p.primitives==null))
                    throw new IOException("Declare one geometry source for ray.scene");
                if (p.triangles!=null) {
                    p.triangles.validate();
                    triangles=p.triangles;
                } else {
                    var desc=p.primitives;
                    if (desc.type()==null || desc.count()==null || desc.count().isBlank() ||
                            java.util.Arrays.stream(data.buffers).noneMatch(b -> b.binding==desc.binding()))
                        throw new IOException("Invalid primitive source for "+p.name);
                    primitives=desc;
                }
            } else if (p.triangles!=null || p.primitives!=null) {
                throw new IOException("Geometry sources require an acceleration pass");
            }
        }
        if (reads(Input.raySections) && triangles==null)
            throw new IOException("ray.sections requires terrain triangles");
        if (reads(Input.acceleration) && triangles==null && primitives==null)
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
        if (capture!=null) SceneAccess.validate(this);
        if (steps.length==0) throw new IOException("Empty frame graph");
    }
}
