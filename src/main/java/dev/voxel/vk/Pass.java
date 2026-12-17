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
    CLOUD_SHADOW, CLOUD_ROWS, CLOUD_COLUMNS, MAP_FEATURES, MAP_SCATTER, MAP_COMPOSE, ENVIRONMENT, STARLIGHT,
    BOUNDS, RIDGE, THERMAL, RAY_BUILD, SHADOW, SUN_CLEAR, SUN_REQUEST, SUN_PAGES, SUNLIGHT, IRRADIANCE, PANELS, FILTER,
    WIND_ROWS, WIND_COLUMNS, CAUSTIC_CLEAR, CAUSTIC_TRACE, CAUSTIC_FILTER,
    FROXEL, INTEGRATE, CLOUD_FEATURES, CLOUD_SCATTER, CLOUD_COMPOSE, VOLUME,
    SURFACES, HORIZON, GALAXY, ISLANDS, WEATHER_CLEAR, PRECIPITATION,
    RAY_VISIBILITY, RAY_FILTER, RAY_STABILIZE, LIGHTING, RAY_LIGHTING, GLOSS, POLISH, WATER, TEMPORAL, EXPOSURE, BLOOM, PYRAMID, GLARE, RESOLVE;

    static final int DISK_TILE = 64;
    static final Pass[] ORDER = values();
    private static final Pattern INCLUDE = Pattern.compile("#include \"([a-z_0-9]+[.]glsl)\"");
    final String name = name().toLowerCase(Locale.ROOT);

    boolean rayPass() {
        return this==RAY_VISIBILITY || this==RAY_FILTER || this==RAY_STABILIZE || this==RAY_LIGHTING;
    }
    boolean inference() { return this==CLOUD_SCATTER || this==MAP_SCATTER; }
    boolean predicted() { return this==CLOUD_FEATURES || this==CLOUD_COMPOSE || this==MAP_FEATURES || this==MAP_COMPOSE; }
    boolean shouldCompile(boolean matrices, boolean rays) {
        return this!=SURFACES && this!=RAY_BUILD && !inference() && (matrices || !predicted()) && (rays || !rayPass());
    }

    private static String header(boolean rayQuery) {
        return (rayQuery ? "#version 460\n" : "#version 450\n") +
                "#extension GL_GOOGLE_cpp_style_line_directive : enable\n";
    }

    static String inference(Path directory, String shader) throws IOException {
        StringBuilder out=new StringBuilder(header(false));
        append(out,directory.resolve("inference"),shader+".comp");
        return out.toString();
    }

    String load(Path directory) throws IOException {
        boolean query = this == RAY_VISIBILITY || this == RAY_LIGHTING;
        StringBuilder out = new StringBuilder(header(query));
        if(query) out.append("#extension GL_EXT_ray_query : require\n#extension GL_EXT_buffer_reference2 : require\n");
        if(this==RAY_LIGHTING) out.append("#define RAY_SHADOWS\n");
        if(this==CLOUD_COMPOSE || this==MAP_COMPOSE) out.append("#define CLOUD_PREDICTION\n");
        if(this==MAP_FEATURES || this==MAP_COMPOSE) out.append("#define CLOUD_MAP\n");
        append(out, directory, "frame.glsl");
        Pass source=switch(this) {
            case RAY_LIGHTING -> LIGHTING;
            case MAP_COMPOSE -> ENVIRONMENT;
            case MAP_FEATURES -> CLOUD_FEATURES;
            case CLOUD_COMPOSE -> VOLUME;
            default -> this;
        };
        append(out, directory, source.name + ".comp");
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
