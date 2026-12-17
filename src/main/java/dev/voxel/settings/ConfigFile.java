package dev.voxel.settings;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.file.*;
import java.util.Arrays;

/** Storage for one option schema. A writer only touches the keys it owns.
 * The built-in shader and renderer can keep the existing file without
 * sharing drafts, preset/reset operations or live state. */
public final class ConfigFile<K extends Enum<K> & ConfigFile.Key> {
    public interface Key {
        Field field();
    }
    public record Field(String key, int initial, int min, int max, boolean toggle) {}

    private final K[] keys;
    private final Path path;

    public ConfigFile(String file, K[] keys) {
        this.path = FabricLoader.getInstance().getConfigDir().resolve(file);
        this.keys = keys;
    }

    private JsonObject read() throws IOException {
        if (!Files.exists(path)) return new JsonObject();
        try (var reader = Files.newBufferedReader(path)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    public int[] load() {
        int[] values = Arrays.stream(keys).mapToInt(k -> k.field().initial).toArray();
        try {
            var json = read();
            for (K key : keys) {
                var field = key.field();
                var entry = json.get(field.key);
                if (entry == null || !entry.isJsonPrimitive()) continue;
                var v = entry.getAsJsonPrimitive();
                if (field.toggle && v.isBoolean()) values[key.ordinal()] = v.getAsBoolean() ? 1 : 0;
                if (!field.toggle && v.isNumber()) {
                    double x = v.getAsDouble();
                    if (x >= field.min && x <= field.max) values[key.ordinal()] = (int)Math.round(x);
                }
            }
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ConfigFile.class).warn("Cannot read {}",path,e);
        }
        return values;
    }

    public boolean save(int[] values) {
        try {
            var json = read();
            for (K key : keys) {
                var field = key.field();
                int value = values[key.ordinal()];
                if (field.toggle) json.addProperty(field.key,value != 0);
                else json.addProperty(field.key,value);
            }
            Files.createDirectories(path.getParent());
            Path temp = path.resolveSibling(path.getFileName()+".tmp");
            Files.writeString(temp,new GsonBuilder().setPrettyPrinting().create().toJson(json)+"\n");
            try { Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING); }
            return true;
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ConfigFile.class).error("Cannot save {}",path,e);
            return false;
        }
    }
}
