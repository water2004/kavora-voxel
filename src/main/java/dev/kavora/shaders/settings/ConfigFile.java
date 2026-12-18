package dev.kavora.shaders.settings;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.*;

/** JSON I/O only. The video and shader settings have separate schemas. */
public final class ConfigFile {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private ConfigFile() {}

    public static JsonObject read(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    public static void write(Path path, JsonObject data) throws IOException {
        var parent = Files.createDirectories(path.toAbsolutePath().getParent());
        var tmp = Files.createTempFile(parent,".kavora-", ".tmp");
        try {
            Files.writeString(tmp, JSON.toJson(data)+"\n");
            try { Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING); }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
