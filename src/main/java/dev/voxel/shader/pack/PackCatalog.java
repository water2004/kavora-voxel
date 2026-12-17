package dev.voxel.shader.pack;

import dev.voxel.shader.spi.PackAdapter;
import dev.voxel.vk.GraphPlan;
import dev.voxel.vk.PackSpec;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static dev.voxel.KavoraVoxel.LOG;

/** Discover data packs without adding anything to the Java class path.
 * The selected archive outlives asynchronous compilation and all GPU uploads. */
final class PackCatalog implements AutoCloseable {
    record Entry(String id,String name,Path path) {}
    private final Path selection=FabricLoader.getInstance().getConfigDir().resolve("kavora-shaders/active.txt");
    final List<Entry> entries=new ArrayList<>();
    private FileSystem archive;
    GraphPlan plan;
    PackControls controls;
    String selected;
    static final String OFF="off";

    private final Path dir=Path.of(System.getProperty("voxel.packDir",
            FabricLoader.getInstance().getGameDir().resolve("shaderpacks").toString()));

    PackCatalog(String requested) {
        try {
            Files.createDirectories(dir);
            String override=requested==null ? System.getProperty("voxel.pack") : requested;
            selected=override!=null ? override : Files.isRegularFile(selection) ? Files.readString(selection).strip() : "";
            scan();
            if (selected.isEmpty()) selected=entries.size()==1 ? entries.getFirst().id : OFF;
            if (selected.equals(OFF)) {
                LOG.info("No shader pack selected, using Minecraft rendering ({} available)",entries.size());
                return;
            }
            var matches=entries.stream().filter(e->e.id.equals(selected)).toList();
            if (matches.size()!=1) {
                LOG.warn("Shader pack {} is missing or ambiguous, using Minecraft rendering",selected);
                return;
            }
            var entry=matches.getFirst();
            Path path=entry.path;
            if (!Files.isDirectory(path)) archive=FileSystems.newFileSystem(path);
            var spec=PackSpec.open(PackSpec.resolve(archive==null?path:archive.getPath("/"),PackSpec.DIRECTORY));
            if (!entry.id.equals(spec.id)) throw new IOException("Pack changed during selection");
            PackAdapter.Exports.valueOf(spec.exports);
            var graph=new GraphPlan(spec);
            controls=new PackControls(spec);
            plan=graph;
            LOG.info("Selected shader pack {} from {} ({} passes, exports {}, voxels {})",
                    spec.id,path.getFileName(),spec.passCount(),spec.exports,spec.voxels());
        } catch (IOException | RuntimeException e) {
            LOG.error("Cannot open selected shader pack, using Minecraft rendering",e);
            close();
        }
    }

    void scan() {
        entries.clear();
        try (var paths=Files.list(dir)) {
            for (var path:paths.sorted().toList()) inspect(path);
        } catch (IOException e) {
            LOG.warn("Cannot scan shader packs in {}",dir,e);
        }
    }

    private void inspect(Path path) {
        boolean folder=Files.isDirectory(path);
        if (!folder && !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) return;
        try(var fs=folder?null:FileSystems.newFileSystem(path)) {
            var root=folder?path:fs.getPath("/");
            if (!Files.isRegularFile(root.resolve(PackSpec.DIRECTORY).resolve(PackSpec.MANIFEST))) return;
            var spec=PackSpec.header(PackSpec.resolve(root,PackSpec.DIRECTORY));
            if (spec.id.equals(OFF)) throw new IOException("Reserved pack ID");
            entries.add(new Entry(spec.id,spec.name,path));
        } catch (IOException | RuntimeException e) {
            LOG.warn("Skipping invalid shader pack {}",path.getFileName(),e);
        }
    }

    boolean choose(String id) {
        try {
            Files.createDirectories(selection.getParent());
            Files.writeString(selection,id+System.lineSeparator());
            selected=id;
            return true;
        } catch(IOException e) {
            LOG.error("Cannot save pack selection",e);
            return false;
        }
    }

    @Override public void close() {
        if (archive!=null) try { archive.close(); }
        catch(IOException e) { LOG.warn("Could not close shader pack",e); }
        archive=null;
    }
}
