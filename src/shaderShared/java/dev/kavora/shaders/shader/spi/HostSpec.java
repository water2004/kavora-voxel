package dev.kavora.shaders.shader.spi;

import java.util.Set;

/** Game-side ownership. Independent of the pack's programs, resources and quality options. */
public record HostSpec(Set<Effect> owns, Terrain terrain) {
    public static final HostSpec VANILLA = new HostSpec(Set.of(), Terrain.VANILLA);

    public HostSpec {
        owns = Set.copyOf(owns);
    }

    /** These draws run inside the classic terrain pass, before end-of-world post processing. */
    public boolean needsWorldPass() {
        for (Effect effect : owns) if (effect.phase == Phase.WORLD) return true;
        return false;
    }

    public enum Terrain { VANILLA, RENDER_DISTANCE }
    public enum Phase { EXTRACTION, WORLD, OVERLAY, TICK, COMPOSITION }

    public enum Effect {
        HAND("layer.hand", Phase.COMPOSITION),
        FORWARD("layer.forward", Phase.COMPOSITION),
        CLOUDS("sky.clouds", Phase.WORLD),
        PRECIPITATION("weather.precipitation", Phase.WORLD),
        RAIN_SPLASH("particles.rain_splash", Phase.TICK),
        UNDERWATER("particles.underwater", Phase.TICK),
        WATER_OVERLAY("overlay.water", Phase.OVERLAY),
        VIGNETTE("overlay.vignette", Phase.EXTRACTION);

        public final String id;
        public final Phase phase;

        Effect(String id, Phase phase) {
            this.id = id;
            this.phase = phase;
        }
    }
}
