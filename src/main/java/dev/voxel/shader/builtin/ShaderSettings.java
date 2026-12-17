package dev.voxel.shader.builtin;

import dev.voxel.settings.ConfigFile;
import java.nio.ByteBuffer;
import java.util.Arrays;

import static dev.voxel.shader.builtin.ShaderOption.*;

/** The built-in shader's preview, presets and uniform layout. */
public final class ShaderSettings {
    private static final ConfigFile<ShaderOption> FILE = new ConfigFile<>("kavora-voxel.json",ShaderOption.values());
    private static volatile ShaderSettings saved = new ShaderSettings(FILE.load()), current = saved;
    private final int[] values;

    private ShaderSettings(int[] values) { this.values=values; }
    public static ShaderSettings saved() { return saved; }
    public static ShaderSettings live() { return current; }
    public int get(ShaderOption option) { return values[option.ordinal()]; }
    public boolean on(ShaderOption option) { return get(option)!=0; }
    public float scale(ShaderOption option) { return get(option)*.01f; }
    public boolean same(ShaderSettings other) { return Arrays.equals(values, other.values); }

    public ShaderSettings with(ShaderOption option,int value) {
        if (get(option)==value) return this;
        int[] next=values.clone();
        next[option.ordinal()]=Math.clamp(value,option.min,option.max);
        return new ShaderSettings(next);
    }

    public boolean invalidatesHistory(ShaderSettings previous) {
        if (previous == null) return true;
        for (ShaderOption o : ShaderOption.values()) {
            if (o.page == Page.IMAGE || o == SHADOW_TEXELS) continue;
            if (get(o) != previous.get(o)) return true;
        }
        return false;
    }

    public static void preview(ShaderSettings next) { current=next; }

    public boolean save() {
        if (!same(saved) && !FILE.save(values)) return false;
        saved=current=this;
        return true;
    }

    // Exactly seven std140 vectors appended to Camera. Booleans share the
    // float layout so the same frame can drive all passes without recompiling.
    public static final int UNIFORM_BYTES=7*16;
    public void write(ByteBuffer b, boolean temporal) {
        b.putFloat(scale(SUN)).putFloat(scale(SKY_LIGHT)).putFloat(scale(LAMPS)).putFloat(scale(BOUNCE));
        b.putFloat(scale(SHADOWS)).putFloat(scale(OCCLUSION)).putFloat(scale(EMISSIVE)).putFloat(scale(GLASS_TINT));
        b.putFloat(on(CLOUDS)?scale(COVER):-1).putFloat(scale(CLOUD_SHADOW)).putFloat(scale(GALAXY)).putFloat(scale(STARS));
        b.putFloat(scale(FOG)).putFloat(scale(SHAFTS)).putFloat(scale(WETNESS)).putFloat(scale(RIPPLES));
        b.putFloat(scale(WAVES)).putFloat(scale(ABSORPTION)).putFloat(scale(CAUSTICS)).putFloat(scale(BEAMS));
        b.putFloat(get(EXPOSURE)*.1f).putFloat(get(AUTO_EXPOSURE)).putFloat(scale(BLOOM)).putFloat(scale(VIGNETTE));
        b.putFloat(scale(SATURATION)).putFloat(scale(CONTRAST)).putFloat(scale(WARMTH)).putFloat(temporal ? 1 : 0);
    }
}
