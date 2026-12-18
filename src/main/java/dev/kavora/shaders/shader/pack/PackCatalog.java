package dev.kavora.shaders.shader.pack;

import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.shader.spi.PackAdapter;
import dev.kavora.shaders.vk.GraphPlan;
import dev.kavora.shaders.vk.PackSpec;

import java.io.IOException;
import java.nio.file.*;

import static dev.kavora.shaders.KavoraShaders.LOG;

/** One selected payload. Its archive outlives asynchronous compilation and uploads. */
final class PackCatalog implements AutoCloseable {
    private FileSystem archive;
    GraphPlan plan;
    GameValues values;
    PackControls controls;
    String selected;

    PackCatalog(String requested) {
        try {
            var entries = PackLibrary.scan();
            selected = requested != null ? requested : System.getProperty("voxel.pack", VideoSettings.current().pack());
            if (selected == null && entries.size() == 1) selected = entries.getFirst().file();
            var entry = entries.stream().filter(e -> e.file().equals(selected)).findFirst().orElse(null);
            if (entry == null) {
                LOG.info("No installed shader pack selected, using Minecraft rendering ({} available)",entries.size());
                return;
            }
            var path = entry.path();
            if (!Files.isDirectory(path)) archive = FileSystems.newFileSystem(path);
            Path root = archive == null ? path : archive.getPath("/");
            var spec = PackSpec.open(PackSpec.resolve(root,PackSpec.DIRECTORY));
            if (!entry.id().equals(spec.id)) throw new IOException("Pack changed during selection");
            dev.kavora.shaders.terrain.SceneTargets.validate(spec.capture);
            var graph = new GraphPlan(spec);
            controls = new PackControls(spec,entry.settings());
            values=new GameValues(spec.params.queries,spec.biomes);
            plan = graph;
            LOG.info("Selected shader pack {} from {} ({} passes, motion {}, reconstruction {}, voxels {})",
                    spec.id,entry.file(),spec.passCount(),spec.interpolation(),spec.reconstruction(),spec.voxels());
        } catch (IOException | RuntimeException e) {
            LOG.error("Cannot open shader pack {}",selected,e);
            close();
        }
    }

    @Override public void close() {
        if (archive!=null) try { archive.close(); }
        catch(IOException e) { LOG.warn("Could not close shader pack",e); }
        archive=null;
    }
}
