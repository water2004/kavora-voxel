package dev.kavora.shaders.vk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.regex.Pattern;

/** One source snapshot per compilation. All include names are relative to the
 * shader root, with api/ reserved for loader-provided headers. */
final class ShaderSources {
    private static final Pattern INCLUDE = Pattern.compile("#include\\s+\"([a-z0-9_]+(?:/[a-z0-9_]+)*\\.glsl)\"");
    private static final Pattern ID=Pattern.compile("\\bKV_ID\\(\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"\\s*\\)");
    private static final String LINES = "#extension GL_GOOGLE_cpp_style_line_directive : enable\n";
    private final Path directory;
    private final HashMap<String, String[]> cache = new HashMap<>();
    private final ArrayDeque<String> stack = new ArrayDeque<>();

    private final PackSpec spec;
    private final String bindings;

    ShaderSources(PackSpec spec, Path override) throws IOException {
        this(spec,override,true);
    }

    ShaderSources(PackSpec spec,Path override,boolean indexed) throws IOException {
        this.spec=spec;
        var header=new StringBuilder();
        if (indexed && spec.modelTextures.length>0)
            header.append("#extension GL_EXT_nonuniform_qualifier : require\n#define KV_MODEL_INDEXING 1\n");
        header.append("#define KV_API ").append(spec.api).append('\n');
        header.append("#define KV_MODEL_CHANNELS ").append(spec.modelTextures.length).append("u\n");
        for (int i=0;i<spec.modelTextures.length;i++)
            header.append("#define KV_TEXTURE_").append(spec.modelTextures[i]).append(' ').append(i).append("u\n");
        if (spec.sections!=null) {
            var size=spec.sections;
            header.append("#define KV_SECTIONS ivec3(").append(size.x()).append(',')
                    .append(size.y()).append(',').append(size.z()).append(")\n");
            header.append("#define KV_PAGE_COUNT ").append(size.pages()).append('\n');
        }
        if (spec.region!=null) {
            var size=spec.region;
            header.append("#define KV_REGION ivec3(").append(size.x()).append(',')
                    .append(size.y()).append(',').append(size.z()).append(")\n");
            header.append("#define KV_REGION_PAGES ").append(size.pages()).append('\n');
        }
        if (spec.reconstruction()) {
            var resolve=spec.data.presentation.resolve();
            header.append("#define KV_TEMPORAL_HDR\n#define KV_RESOLVED_BINDING ")
                    .append(spec.data.image(resolve.target()).sampled).append('\n');
        }
        if (spec.triangles!=null && spec.triangles.payload()!=TrianglePlan.Payload.none) {
            define(header,"KV_RAY_","stride",spec.triangles.stride());
            define(header,"KV_RAY_","all",spec.triangles.payload()==TrianglePlan.Payload.all?1:0);
            int offset=1;
            for (var field:spec.triangles.attributes()) {
                define(header,"KV_RAY_",field.name(),offset);
                offset+=field.words;
            }
        }
        var materials=spec.materials;
        if (!materials.defaults.isEmpty()) {
            define(header,"KV_","attributeCount",materials.defaults.size());
            define(header,"KV_","materialStride",materials.stride());
            define(header,"KV_","attributeWords",materials.attributeWords());
            int column=0;
            for (var key:materials.defaults.keySet()) define(header,"KV_ATTR_",key,column++);
        }
        // Pack aliases and the shared headers live in distinct namespaces.
        // Headers resolve by semantic path, even if a pack chooses a different alias.
        spec.data.imports.forEach((alias,binding) -> define(header,"KV_BIND_",alias,binding.binding()));
        spec.imports.forEach((input,binding) -> {
            if (Input.standard(input)) define(header,"KV_INPUT_",input.path().replace('.','_'),binding);
        });
        if (spec.reads(Input.mesh) || spec.reads(Input.meshChanges)) {
            define(header,"KV_TERRAIN_","vertexWords",TerrainLayout.VERTEX_WORDS);
            define(header,"KV_TERRAIN_","quadWords",TerrainLayout.QUAD_WORDS);
            define(header,"KV_TERRAIN_","changeWords",TerrainLayout.CHANGE_WORDS);
            define(header,"KV_TERRAIN_","pageQuads",TerrainLayout.PAGE_QUADS);
            define(header,"KV_TERRAIN_","pageHeaderWords",TerrainLayout.PAGE_HEADER_WORDS);
            define(header,"KV_TERRAIN_","pageWords",TerrainLayout.PAGE_WORDS);
        }
        bindings=header.toString();
        directory = override!=null ? override : spec.file("programs");
    }

    private static void define(StringBuilder header,String prefix,String name,int binding) {
        String key=name.replaceAll("([A-Z])","_$1").toUpperCase(java.util.Locale.ROOT);
        header.append("#define ").append(prefix).append(key).append(' ').append(binding).append('\n');
    }

    record Source(Program.Stage stage,String file,String text) {}

    Source[] program(Pass pass) throws IOException {
        var stages=pass.program.stages;
        var sources=new Source[stages.size()];
        int i=0;
        for (var stage:stages.entrySet()) {
            var out=new StringBuilder("#version 460\n").append(LINES);
            for (String extension:pass.extensions) out.append("#extension ").append(extension).append(" : require\n");
            for (String define:pass.defines) out.append("#define ").append(define).append('\n');
            out.append(bindings);
            if (stage.getKey()==Program.Stage.compute && spec.prelude!=null) append(out,spec.prelude);
            append(out,stage.getValue());
            sources[i++]=new Source(stage.getKey(),stage.getValue(),out.toString());
        }
        return sources;
    }

    String batch(String shader) throws IOException {
        var out=new StringBuilder("#version 450\n").append(LINES);
        append(out,shader);
        return out.toString();
    }

    // RenderPearl expands Minecraft and mod includes (<namespace:file>).
    // Expand only pack-local and loader API includes here.
    String scene(String file) throws IOException {
        var out=new StringBuilder();
        appendScene(out,file);
        if (out.indexOf("#version ")!=0) throw new IOException("Missing #version in "+file);
        return out.toString();
    }

    private void appendScene(StringBuilder out,String file) throws IOException {
        if (stack.contains(file)) throw new IOException("Shader include cycle at "+file);
        stack.addLast(file);
        try {
            for (String line:read(file)) {
                var include=INCLUDE.matcher(line.strip());
                if (include.matches()) appendScene(out,include.group(1));
                else out.append(line).append('\n');
            }
        } finally {
            stack.removeLast();
        }
    }

    private String[] read(String file) throws IOException {
        var lines = cache.get(file);
        if (lines != null) return lines;
        String source;
        if (file.startsWith("api/")) {
            try (var input = ShaderSources.class.getResourceAsStream("/voxel/" + file)) {
                if (input == null) throw new IOException("Resource not found");
                source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
        } else {
            source = Files.readString(PackSpec.resolve(directory,file));
        }
        // Resource names are compile-time literals, never runtime strings in GLSL.
        source=ID.matcher(source).replaceAll(m->Integer.toUnsignedString(m.group(1).hashCode())+"u");
        lines = source.split("\\R");
        cache.put(file, lines);
        return lines;
    }

    private static void line(StringBuilder out, String file, int number) {
        out.append("#line ").append(number).append(" \"").append(file).append("\"\n");
    }

    private void append(StringBuilder out, String file) throws IOException {
        if (stack.contains(file))
            throw new IOException("Shader include cycle: " + String.join(" -> ", stack) + " -> " + file);
        stack.addLast(file);
        try {
            String[] lines;
            try {
                lines = read(file);
            } catch (IOException missing) {
                throw new IOException("Cannot load shader " + String.join(" -> ", stack), missing);
            }
            int first = 0;
            if (out.isEmpty()) {
                if (!lines[0].startsWith("#version ")) throw new IOException("Missing #version in " + file);
                out.append(lines[0]).append('\n').append(LINES).append(bindings);
                first = 1;
            }
            line(out, file, first + 1);
            for (int i = first; i < lines.length; i++) {
                String text = lines[i].stripLeading();
                if (!text.startsWith("#include")) {
                    out.append(lines[i]).append('\n');
                    continue;
                }
                var matcher = INCLUDE.matcher(text.stripTrailing());
                if (!matcher.matches()) throw new IOException("Invalid shader include " + file + ":" + (i + 1));
                append(out, matcher.group(1));
                line(out, file, i + 2);
            }
        } finally {
            stack.removeLast();
        }
    }
}
