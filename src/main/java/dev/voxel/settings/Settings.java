package dev.voxel.settings;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.voxel.KavoraVoxel;
import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.Arrays;
import static dev.voxel.settings.Option.*;

/** Immutable per-frame values. A preview never writes the user's configuration. */
public final class Settings {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("kavora-voxel.json");
    private static final Settings INITIAL = load();
    private static volatile Settings saved = INITIAL, current = INITIAL;
    private final int[] values;

    private Settings(int[] values) { this.values=values; }
    public static Settings saved() { return saved; }
    public static Settings live() { return current; }
    public static Settings startup() { return INITIAL; }
    public int get(Option option) { return values[option.ordinal()]; }
    public boolean on(Option option) { return get(option)!=0; }
    public float scale(Option option) { return get(option)*.01f; }
    public boolean same(Settings other) { return Arrays.equals(values, other.values); }

    public Settings with(Option option,int value) {
        if (get(option)==value) return this;
        int[] next=values.clone();
        next[option.ordinal()]=Math.clamp(value,option.min,option.max);
        return new Settings(next);
    }

    boolean qualityRestartRequired() {
        for (Option o : Option.values()) if (!o.video() && o.restart && get(o) != INITIAL.get(o)) return true;
        return false;
    }

    public boolean invalidatesHistory(Settings previous) {
        if (previous == null) return true;
        for (Option o : Option.values()) {
            if (o.restart || o.page == Page.IMAGE || o == SHADOW_TEXELS || o == STREAM_US) continue;
            if (get(o) != previous.get(o)) return true;
        }
        return false;
    }

    private static Settings load() {
        int[] values = Arrays.stream(Option.values()).mapToInt(o -> o.initial).toArray();
        if (!Files.exists(FILE)) return new Settings(values);
        try (var reader=Files.newBufferedReader(FILE)) {
            var json=JsonParser.parseReader(reader).getAsJsonObject();
            for (Option o:Option.values()) {
                var field=json.get(o.key);
                if (field==null || !field.isJsonPrimitive()) continue;
                var v=field.getAsJsonPrimitive();
                if (o.toggle() && v.isBoolean()) values[o.ordinal()]=v.getAsBoolean() ? 1 : 0;
                if (!o.toggle() && v.isNumber()) {
                    double x=v.getAsDouble();
                    if (x>=o.min && x<=o.max) values[o.ordinal()]=(int)Math.round(x);
                }
            }
        } catch (IOException | RuntimeException e) {
            KavoraVoxel.LOG.warn("Cannot read {}",FILE,e);
        }
        return new Settings(values);
    }

    static void preview(Settings next) { current=next; }
    public boolean save() {
        if (!same(saved) || !Files.exists(FILE)) {
            var json=new JsonObject();
            for (Option o:Option.values()) {
                if (o.toggle()) json.addProperty(o.key,on(o));
                else json.addProperty(o.key,get(o));
            }
            Path temp=FILE.resolveSibling(FILE.getFileName()+".tmp");
            try {
                Files.createDirectories(FILE.getParent());
                Files.writeString(temp,new GsonBuilder().setPrettyPrinting().create().toJson(json)+"\n");
                try { Files.move(temp,FILE,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException e) { Files.move(temp,FILE,StandardCopyOption.REPLACE_EXISTING); }
            } catch (IOException e) {
                KavoraVoxel.LOG.error("Failed to save {}",FILE,e);
                return false;
            }
        }
        saved=current=this;
        return true;
    }

    // Exactly seven std140 vectors appended to Camera. Booleans share the
    // float layout so the same frame can drive all passes without recompiling.
    public static final int UNIFORM_BYTES=7*16;
    public void write(ByteBuffer b) {
        b.putFloat(scale(SUN)).putFloat(scale(SKY_LIGHT)).putFloat(scale(LAMPS)).putFloat(scale(BOUNCE));
        b.putFloat(scale(SHADOWS)).putFloat(scale(OCCLUSION)).putFloat(scale(EMISSIVE)).putFloat(scale(GLASS_TINT));
        b.putFloat(on(CLOUDS)?scale(COVER):-1).putFloat(scale(CLOUD_SHADOW)).putFloat(scale(GALAXY)).putFloat(scale(STARS));
        b.putFloat(scale(FOG)).putFloat(scale(SHAFTS)).putFloat(scale(WETNESS)).putFloat(scale(RIPPLES));
        b.putFloat(scale(WAVES)).putFloat(scale(ABSORPTION)).putFloat(scale(CAUSTICS)).putFloat(scale(BEAMS));
        b.putFloat(get(EXPOSURE)*.1f).putFloat(get(AUTO_EXPOSURE)).putFloat(scale(BLOOM)).putFloat(scale(VIGNETTE));
        b.putFloat(scale(SATURATION)).putFloat(scale(CONTRAST)).putFloat(scale(WARMTH)).putFloat(get(TAA));
    }
}
