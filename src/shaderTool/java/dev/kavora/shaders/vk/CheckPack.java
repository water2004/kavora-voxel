package dev.kavora.shaders.vk;

import org.lwjgl.system.MemoryUtil;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK12.*;

/** Offline API consumer. No Minecraft bootstrap, Vulkan device or execution of pack code. */
public final class CheckPack {
    public static void main(String[] args) throws Exception {
        if (args.length==0) throw new IllegalArgumentException("Use checkPack -Ppack=path [-Ppass=name]");
        var path=Path.of(args[0]);
        try (var zip=Files.isDirectory(path)?null:FileSystems.newFileSystem(path)) {
            var root=zip==null?path:zip.getPath("/");
            if (zip!=null || Files.isDirectory(root.resolve(PackSpec.DIRECTORY))) root=root.resolve(PackSpec.DIRECTORY);
            var spec=PackSpec.open(root);
            var plan=new GraphPlan(spec);
            System.out.println(spec.id+" (API "+spec.api+") "+spec.steps.length+" passes");
            checkAssets(spec);
            var options=new Expressions();
            for (var o:spec.controls.options) options.declare(o.key());
            for (var o:spec.controls.options) {
                if (o.enabled()!=null) options.compile(o.enabled());
                if (!Set.of("TOGGLE","PCT","EV","PX","NUMBER").contains(o.unit()))
                    throw new IllegalArgumentException("Unknown unit for "+o.key());
            }
            String filter=args.length>1 ? args[1] : null;
            if (filter!=null && plan.operation(filter).pass.program==null)
                throw new IllegalArgumentException(filter+" has no program. Omit -Ppass to check the entire pack.");
            int graph=0, scenes=0;
            try (var compiler=new ShaderCompiler()) {
                var shaders=new ShaderSources(spec,null);
                var fallback=spec.modelTextures.length==0 ? null : new ShaderSources(spec,null,false);
                for (var pass:spec.steps) {
                    if (pass.program==null || filter!=null && !pass.name.equals(filter)) continue;
                    try {
                        graph+=checkProgram(spec,pass,compiler,shaders,spec.modelTextures.length!=0);
                        if (fallback!=null) graph+=checkProgram(spec,pass,compiler,fallback,false);
                    } catch (RuntimeException | IOException error) {
                        throw new IllegalArgumentException("Pass "+pass.name+" — "+error.getMessage(),error);
                    }
                }
                if (filter==null && spec.hasBatch()) {
                    var seen=new HashSet<String>();
                    for (var k:spec.program.kernels()) if (seen.add(k.shader())) {
                        compiler.compile(k.shader(),shaders.batch(k.shader()),shaderc_compute_shader);
                        graph++;
                    }
                }
            }
            if (filter==null && spec.capture!=null) scenes=checkScenes(spec);
            System.out.println("OK  graph/batch modules="+graph+"  scene modules="+scenes+
                    "  (offline, representative scene variants only)");
        }
    }

    private static int checkProgram(PackSpec spec,Pass pass,ShaderCompiler compiler,ShaderSources shaders,
                                    boolean indexed) throws IOException {
        var usage=new ProgramBindings(spec,pass,indexed);
        var sources=shaders.program(pass);
        for (var source:sources) {
            byte[] binary=compiler.compile(source);
            var data=MemoryUtil.memAlloc(binary.length);
            try {
                usage.read(data.put(binary).flip(),switch (source.stage()) {
                    case compute -> VK_SHADER_STAGE_COMPUTE_BIT;
                    case vertex -> VK_SHADER_STAGE_VERTEX_BIT;
                    case fragment -> VK_SHADER_STAGE_FRAGMENT_BIT;
                });
            } finally { MemoryUtil.memFree(data); }
        }
        usage.finish();
        return sources.length;
    }

    private static void checkAssets(PackSpec spec) throws IOException {
        for (var b:spec.data.buffers) if (b.file()!=null) {
            int bytes=Integer.parseInt(b.bytes());
            if (bytes<=0 || (bytes&3)!=0) throw new IOException("Expected positive word-aligned size for "+b.file());
            checkBytes(spec,b.file(),bytes);
        }
        for (var t:spec.data.textures) {
            var f=PackSpec.Format.valueOf(t.format());
            int[] dims=t.size();
            int layers=Math.max(1,t.layers()), levels=Math.max(1,t.levels());
            if (f.depth || dims.length<2 || dims.length>3 || dims.length==3 && layers>1 ||
                    Arrays.stream(dims).anyMatch(n->n<1) ||
                    levels>32-Integer.numberOfLeadingZeros(Arrays.stream(dims).max().orElseThrow()))
                throw new IOException("Invalid texture dimensions or format "+t.file());
            long bytes=0;
            for (int m=0;m<levels;m++) {
                long level=(long)layers*f.bytes;
                for (int d:dims) level=Math.multiplyExact(level,Math.max(d>>m,1));
                bytes=Math.addExact(bytes,level);
            }
            checkBytes(spec,t.file(),bytes);
        }
        if (spec.hasBatch()) spec.file(spec.program.data());
    }

    private static void checkBytes(PackSpec spec,String file,long bytes) throws IOException {
        long actual=Files.size(spec.file(file));
        if (bytes!=actual) throw new IOException(file+" expected "+bytes+" bytes, found "+actual);
    }

    // Scene programs are linked by name at runtime. Resolve game includes from
    // the actual Gradle runtime classpath and let shaderc assign temporary slots.
    private static final Pattern INCLUDE=Pattern.compile("#include\\s+<([a-z0-9_.-]+):([a-z0-9_./-]+)>");
    private static String expand(String source,Set<String> stack) throws IOException {
        var out=new StringBuilder();
        for (var line:source.split("\\R")) {
            var m=INCLUDE.matcher(line.strip());
            if (!m.matches()) { out.append(line).append('\n'); continue; }
            var path="/assets/"+m.group(1)+"/shaders/include/"+m.group(2);
            if (path.contains("..") || !stack.add(path)) throw new IOException("Invalid or cyclic include "+path);
            try (var in=CheckPack.class.getResourceAsStream(path)) {
                if (in==null) throw new IOException("Missing game include "+path);
                out.append(expand(new String(in.readAllBytes(),StandardCharsets.UTF_8),stack));
            }
            stack.remove(path);
        }
        return out.toString();
    }

    private static int checkScenes(PackSpec spec) throws IOException {
        int compiled=0;
        try (var compiler=new ShaderCompiler(true)) {
            for (var stage:SceneSpec.Stage.values()) {
                var p=spec.capture.program(stage);
                if (p==null) continue;
                var variants=new ArrayList<String>();
                switch (stage) {
                    case opaque -> { variants.add("USE_VERTEX_COMPRESSION"); variants.add("USE_VERTEX_COMPRESSION CUTOUT"); }
                    case translucent -> variants.add("USE_VERTEX_COMPRESSION TRANSPARENT");
                    case actor -> {
                        variants.add(""); variants.add("BLOCK_INPUT ALPHA_CUTOUT=0.1"); variants.add("ACTOR_BLEND NO_OVERLAY");
                        if (p.targets().length>0) { variants.add("ACTOR_DATA"); variants.add("ACTOR_DATA MOTION_READ"); }
                    }
                    case shadow -> { variants.add(""); variants.add("BLOCK_INPUT ALPHA_CUTOUT=0.1"); }
                    case hand -> { variants.add(""); variants.add("HAND_BLEND"); if (p.targets().length>0) variants.add("HAND_DATA"); }
                }
                if (spec.capture.usesLab()) switch (stage) {
                    case opaque,translucent -> variants.add(variants.getFirst()+" LAB_PBR");
                    case actor -> variants.add("ACTOR_DATA LAB_TARGET LAB_PBR LAB_SINGLE LAB_HAS_N LAB_HAS_S");
                    default -> {}
                }
                var vertex=expand(p.vertex(),new HashSet<>());
                var fragment=expand(p.fragment(),new HashSet<>());
                for (var variant:variants) {
                    var label="scene/"+stage+" ["+variant+"]";
                    String defines=variant.isEmpty()?"":"#define "+variant.replace(" ","\n#define ").replace('=',' ')+"\n";
                    compiler.compile(label+".vsh",insert(vertex,defines),shaderc_vertex_shader);
                    compiler.compile(label+".fsh",insert(fragment,defines),shaderc_fragment_shader);
                    compiled+=2;
                }
            }
        }
        return compiled;
    }

    private static String insert(String source,String defines) {
        int start=source.indexOf('\n')+1;
        return source.substring(0,start)+defines+source.substring(start);
    }
}
