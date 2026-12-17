package dev.voxel.vk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.regex.Pattern;

/** One source snapshot per compilation. All include names are relative to the
 * shader root, both in the jar and in the live development directory. */
final class ShaderSources {
    private static final Pattern INCLUDE = Pattern.compile("#include\\s+\"([a-z0-9_]+(?:/[a-z0-9_]+)*\\.glsl)\"");
    private static final String LINES = "#extension GL_GOOGLE_cpp_style_line_directive : enable\n";
    private final Path directory;
    private final HashMap<String, String[]> cache = new HashMap<>();
    private final ArrayDeque<String> stack = new ArrayDeque<>();

    ShaderSources(Path directory) { this.directory = directory; }

    String compute(Pass pass) throws IOException {
        boolean query = pass == Pass.RAY_VISIBILITY || pass == Pass.RAY_LIGHTING;
        var out = new StringBuilder(query ? "#version 460\n" : "#version 450\n").append(LINES);
        if (query) out.append("#extension GL_EXT_ray_query : require\n#extension GL_EXT_buffer_reference2 : require\n");
        if (pass == Pass.RAY_LIGHTING) out.append("#define RAY_SHADOWS\n");
        if (pass == Pass.CLOUD_COMPOSE || pass == Pass.MAP_COMPOSE) out.append("#define CLOUD_PREDICTION\n");
        if (pass == Pass.MAP_FEATURES || pass == Pass.MAP_COMPOSE) out.append("#define CLOUD_MAP\n");
        append(out, "frame.glsl");
        append(out, pass.source());
        return out.toString();
    }

    String inference(String shader) throws IOException {
        var out = new StringBuilder("#version 450\n").append(LINES);
        append(out, "inference/" + shader + ".comp");
        return out.toString();
    }

    String surface(String file) throws IOException {
        var out = new StringBuilder();
        append(out, file);
        return out.toString();
    }

    private String[] read(String file) throws IOException {
        var lines = cache.get(file);
        if (lines != null) return lines;
        String source;
        if (directory == null) {
            try (var input = ShaderSources.class.getResourceAsStream("/voxel/" + file)) {
                if (input == null) throw new IOException("Resource not found");
                source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
        } else {
            source = Files.readString(directory.resolve(file));
        }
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
                out.append(lines[0]).append('\n').append(LINES);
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
