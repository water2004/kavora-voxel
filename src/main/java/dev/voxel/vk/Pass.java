package dev.voxel.vk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/** Execution order is also the order of the timestamp columns. */
enum Pass {
    HIZ, SPAN, BRDF, GEODESIC, TRANSMITTANCE, MULTISCATTER, SKYVIEW, CLOUD_NOISE, CLOUD_SPECTRUM, CLOUD_WEATHER, CLOUD_PROFILE,
    CLOUD_BEAM, CLOUD_SKYLIGHT, CLOUD_SHADOW, CLOUD_ROWS, CLOUD_COLUMNS, ENVIRONMENT, STARLIGHT,
    BOUNDS, RIDGE, THERMAL, SHADOW, SUNLIGHT, IRRADIANCE, PANELS, FILTER,
    WIND_ROWS, WIND_COLUMNS, CAUSTIC_CLEAR, CAUSTIC_TRACE, CAUSTIC_FILTER,
    FROXEL, INTEGRATE, VOLUME, SURFACES, HORIZON, GALAXY, ISLANDS, WEATHER_CLEAR, PRECIPITATION,
    LIGHTING, GLOSS, POLISH, WATER, TEMPORAL, EXPOSURE, BLOOM, PYRAMID, GLARE, RESOLVE;

    static final Pass[] ORDER = values();
    private static final Pattern INCLUDE = Pattern.compile("#include \"([a-z_0-9]+[.]glsl)\"");
    final String name = name().toLowerCase(Locale.ROOT);

    String load(Path directory) throws IOException {
        StringBuilder out = new StringBuilder("#version 450\n#extension GL_GOOGLE_cpp_style_line_directive : enable\n");
        append(out, directory, "frame.glsl");
        append(out, directory, name + ".comp");
        return out.toString();
    }

    // Includes are restricted to files shipped in the same resource directory.
    private static void append(StringBuilder out, Path directory, String file) throws IOException {
        String source;
        if (directory == null) {
            try (var input = Pass.class.getResourceAsStream("/voxel/" + file)) {
                if (input == null) throw new IOException("Missing shader " + file);
                source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
        } else {
            source = Files.readString(directory.resolve(file));
        }
        int line = 1;
        out.append("#line 1 \"").append(file).append("\"\n");
        for (String text : source.split("\\R")) {
            var matcher = INCLUDE.matcher(text.trim());
            if (matcher.matches()) {
                append(out, directory, matcher.group(1));
                out.append("#line ").append(line+1).append(" \"").append(file).append("\"\n");
            } else out.append(text).append('\n');
            line++;
        }
    }
}
