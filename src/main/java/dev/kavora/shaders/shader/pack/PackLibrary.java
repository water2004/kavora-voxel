package dev.kavora.shaders.shader.pack;

import dev.kavora.shaders.vk.PackSpec;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static dev.kavora.shaders.KavoraShaders.LOG;

/** Installation identity is the actual file name, never a path supplied by a manifest. */
final class PackLibrary {
    static final Path DIRECTORY = Path.of(System.getProperty("voxel.packDir",
            FabricLoader.getInstance().getGameDir().resolve("shaderpacks").toString())).toAbsolutePath().normalize();

    record Entry(Path path,String name,String id) {
        String file() { return path.getFileName().toString(); }
        Path settings() {
            String suffix=file().toLowerCase(Locale.ROOT).endsWith(".kavora") ? ".settings.json" : ".kavora.json";
            return path.resolveSibling(file()+suffix);
        }
    }

    static List<Entry> scan() {
        var entries = new ArrayList<Entry>();
        try (var paths = Files.list(Files.createDirectories(DIRECTORY))) {
            for (var file : paths.sorted().toList()) {
                try {
                    var entry = inspect(file);
                    if (entry != null) entries.add(entry);
                } catch (IOException | RuntimeException e) {
                    LOG.warn("Skipping unreadable pack {}: {}",file,e.getMessage());
                }
            }
        } catch (IOException e) { LOG.warn("Cannot scan {}",DIRECTORY,e); }
        return entries;
    }

    private static Entry inspect(Path file) throws IOException {
        boolean folder = Files.isDirectory(file);
        String name=file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!folder && ((!name.endsWith(".zip") && !name.endsWith(".kavora")) || !Files.isRegularFile(file))) return null;
        try (var fs = folder ? null : FileSystems.newFileSystem(file)) {
            var root = folder ? file : fs.getPath("/");
            if (!Files.isRegularFile(root.resolve(PackSpec.DIRECTORY).resolve(PackSpec.MANIFEST))) return null;
            var spec = PackSpec.header(PackSpec.resolve(root,PackSpec.DIRECTORY));
            return new Entry(file,spec.name,spec.id);
        }
    }

    /** Stage a complete copy and publish it without replacing an installed file. */
    static String install(Path source) throws IOException {
        source = source.toRealPath();
        var entry = inspect(source);
        if (entry == null) throw new IOException("No Kavora manifest");
        Path dir = Files.createDirectories(DIRECTORY).toRealPath();
        Path target = dir.resolve(entry.file());
        if (Files.exists(target,LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(entry.file());
        if (dir.startsWith(source)) throw new IOException("Source contains the shader pack directory");
        Path staging = Files.createTempDirectory(dir,".install-");
        try {
            var staged = staging.resolve(entry.file());
            if (Files.isDirectory(source)) {
                try (var tree = Files.walk(source)) {
                    for (var path : (Iterable<Path>)tree::iterator) {
                        if (Files.isSymbolicLink(path) || !(Files.isDirectory(path) || Files.isRegularFile(path)))
                            throw new IOException("Expected regular pack files");
                        Files.copy(path,staged.resolve(source.relativize(path)),LinkOption.NOFOLLOW_LINKS);
                    }
                }
            } else {
                Files.copy(source,staged);
            }
            Files.move(staged,target);
            return entry.file();
        } finally {
            try (var tree = Files.walk(staging)) {
                for (var path : tree.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
