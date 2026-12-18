package dev.voxel.settings;

import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static dev.voxel.KavoraVoxel.LOG;

/** Video options are applied independently of the quality preset. */
public final class VideoSettings {
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("kavora-voxel.json");
    private static final VideoSettings INITIAL = load();
    private static volatile VideoSettings current = INITIAL;
    private final int[] values;

    private VideoSettings(int[] values) { this.values = values; }
    public static VideoSettings startup() { return INITIAL; }
    public static VideoSettings current() { return current; }
    public int get(VideoOption key) { return values[key.ordinal()]; }
    public boolean on(VideoOption key) { return get(key)!=0; }
    public float scale(VideoOption key) { return get(key)*.01f; }

    public VideoSettings with(VideoOption key, int value) {
        if (value == get(key)) return this;
        int[] next = values.clone();
        next[key.ordinal()] = Math.clamp(value,key.min,key.max);
        return new VideoSettings(next);
    }

    private static VideoSettings load() {
        int[] values = Arrays.stream(VideoOption.values()).mapToInt(k -> k.initial).toArray();
        try {
            if (Files.exists(FILE)) {
                var json = ConfigFile.read(FILE);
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
        return new VideoSettings(values);
    }

    public boolean save() {
        if (this == current) return true;
        try {
            var json = new JsonObject();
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
