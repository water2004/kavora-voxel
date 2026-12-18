package dev.kavora.shaders.settings;

import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

import static dev.kavora.shaders.KavoraShaders.LOG;

/** The selected file and the renderer switch are published together on Apply. */
public final class VideoSettings {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("kavora-shaders.json");
    private static final VideoSettings INITIAL = load();
    private static volatile VideoSettings current = INITIAL;
    private final int[] values;
    private final String pack;

    private VideoSettings(int[] values, String pack) { this.values = values; this.pack = pack; }
    public static VideoSettings startup() { return INITIAL; }
    public static VideoSettings current() { return current; }
    public String pack() { return pack; }
    public int get(VideoOption key) { return values[key.ordinal()]; }
    public boolean on(VideoOption key) { return get(key)!=0; }
    public float scale(VideoOption key) { return get(key)*.01f; }

    public VideoSettings with(VideoOption key, int value) {
        if (value == get(key)) return this;
        int[] next = values.clone();
        next[key.ordinal()] = Math.clamp(value,key.min,key.max);
        return new VideoSettings(next,pack);
    }

    public VideoSettings select(String name,boolean enable) {
        var selection = Objects.equals(pack,name) ? this : new VideoSettings(values,name);
        return selection.with(VideoOption.ENABLED,enable ? 1 : 0);
    }

    private static VideoSettings load() {
        int[] values = Arrays.stream(VideoOption.values()).mapToInt(k -> k.initial).toArray();
        String pack = null;
        try {
            if (Files.exists(FILE)) {
                var json = ConfigFile.read(FILE);
                if (json.has("pack") && json.get("pack").isJsonPrimitive()) pack = json.get("pack").getAsString();
                for (var key : VideoOption.values()) {
                    var entry = json.get(key.key);
                    if (entry == null || !entry.isJsonPrimitive()) continue;
                    var v = entry.getAsJsonPrimitive();
                    if (key.toggle() && v.isBoolean()) values[key.ordinal()] = v.getAsBoolean() ? 1 : 0;
                    if (!key.toggle() && v.isNumber()) {
                        double x = v.getAsDouble();
                        if (x >= key.min && x <= key.max) values[key.ordinal()] = (int)Math.round(x);
                    }
                }
            }
        } catch (IOException | RuntimeException e) { LOG.warn("Cannot read {}",FILE,e); }
        return new VideoSettings(values,pack);
    }

    public boolean save() {
        if (this == current) return true;
        try {
            var json = Files.exists(FILE) ? ConfigFile.read(FILE) : new JsonObject();
            if (pack != null) json.addProperty("pack",pack);
            else json.remove("pack");
            for (var key : VideoOption.values()) {
                if (key.toggle()) json.addProperty(key.key,on(key));
                else json.addProperty(key.key,get(key));
            }
            ConfigFile.write(FILE,json);
            current = this;
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.error("Cannot save {}",FILE,e);
            return false;
        }
    }
}
