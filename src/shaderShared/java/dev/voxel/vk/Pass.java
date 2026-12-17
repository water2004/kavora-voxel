package dev.voxel.vk;

import java.util.Locale;

/** Execution order is also the order of the timestamp columns. */
enum Pass {
    HIZ, SPAN, BRDF, GEODESIC, TRANSMITTANCE, MULTISCATTER, SKYVIEW, CLOUD_NOISE, CLOUD_SPECTRUM, CLOUD_WEATHER, CLOUD_PROFILE,
    CLOUD_SHADOW, CLOUD_ROWS, CLOUD_COLUMNS, MAP_FEATURES, MAP_SCATTER, MAP_COMPOSE, ENVIRONMENT, STARLIGHT,
    BOUNDS, RIDGE, THERMAL, RAY_BUILD, SHADOW, SUN_CLEAR, SUN_REQUEST, SUN_PAGES, SUNLIGHT, IRRADIANCE, PANELS, FILTER,
    WIND_ROWS, WIND_COLUMNS, CAUSTIC_CLEAR, CAUSTIC_TRACE, CAUSTIC_FILTER,
    FROXEL, INTEGRATE, CLOUD_FEATURES, CLOUD_SCATTER, CLOUD_COMPOSE, VOLUME,
    SURFACES, HORIZON, GALAXY, ISLANDS, WEATHER_CLEAR, PRECIPITATION,
    RAY_VISIBILITY, RAY_FILTER, RAY_STABILIZE, LIGHTING, RAY_LIGHTING, GLOSS, POLISH, WATER, INPUTS, TEMPORAL, EXPOSURE, BLOOM, PYRAMID, GLARE, RESOLVE, UI_COMPOSE;

    static final int DISK_TILE = 64;
    static final Pass[] ORDER = values();
    static final Pass[] WORLD = java.util.Arrays.copyOf(ORDER,RESOLVE.ordinal()+1);
    final String name = name().toLowerCase(Locale.ROOT);

    boolean rayPass() {
        return this==RAY_VISIBILITY || this==RAY_FILTER || this==RAY_STABILIZE || this==RAY_LIGHTING;
    }
    boolean inference() { return this==CLOUD_SCATTER || this==MAP_SCATTER; }
    boolean predicted() { return this==CLOUD_FEATURES || this==CLOUD_COMPOSE || this==MAP_FEATURES || this==MAP_COMPOSE; }
    boolean shouldCompile(boolean matrices, boolean rays, boolean reconstruction) {
        if (this==INPUTS || this==UI_COMPOSE) return reconstruction;
        return this!=SURFACES && this!=RAY_BUILD && !inference() && (matrices || !predicted()) && (rays || !rayPass());
    }

    String source() {
        Pass entry = switch (this) {
            case RAY_LIGHTING -> LIGHTING;
            case MAP_COMPOSE -> ENVIRONMENT;
            case MAP_FEATURES -> CLOUD_FEATURES;
            case CLOUD_COMPOSE -> VOLUME;
            default -> this;
        };
        String group = switch (entry) {
            case BOUNDS, HIZ, SPAN, HORIZON, ISLANDS -> "scene/";
            case GEODESIC, TRANSMITTANCE, MULTISCATTER, SKYVIEW, STARLIGHT, GALAXY, ENVIRONMENT -> "sky/";
            case CLOUD_COLUMNS, CLOUD_FEATURES, CLOUD_NOISE, CLOUD_PROFILE, CLOUD_ROWS, CLOUD_SHADOW, CLOUD_SPECTRUM, CLOUD_WEATHER, FROXEL, INTEGRATE, VOLUME, PRECIPITATION, WEATHER_CLEAR -> "volume/";
            case SHADOW, RIDGE, SUN_CLEAR, SUN_PAGES, SUN_REQUEST, SUNLIGHT, RAY_FILTER, RAY_STABILIZE, RAY_VISIBILITY -> "shadow/";
            case BRDF, IRRADIANCE, PANELS, FILTER, THERMAL, LIGHTING, GLOSS, POLISH -> "lighting/";
            case WIND_COLUMNS, WIND_ROWS, CAUSTIC_CLEAR, CAUSTIC_FILTER, CAUSTIC_TRACE, WATER -> "water/";
            case INPUTS, TEMPORAL, UI_COMPOSE -> "reconstruction/";
            case EXPOSURE, BLOOM, PYRAMID, GLARE, RESOLVE -> "post/";
            default -> "";
        };
        return group + entry.name + ".comp";
    }
}
