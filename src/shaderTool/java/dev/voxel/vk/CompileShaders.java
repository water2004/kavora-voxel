package dev.voxel.vk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

/** Compile the exact sources used by the client. No Vulkan device required. */
public final class CompileShaders {
    public static void main(String[] args) throws IOException {
        Path source = Path.of(args[0]);
        Path output = Files.createDirectories(Path.of(args[1]));
        var kernels = new HashSet<Path>();
        try (var compiler = new ShaderCompiler()) {
            for (Pass pass : Pass.ORDER) {
                byte[] code = compiler.compile(pass, pass.load(source));
                kernels.add(Files.write(output.resolve(pass.name + ".spv"), code));
            }
        }
        // Gradle reuses the generated directory across incremental builds.
        // A renamed or removed pass must not survive in the client jar.
        try (var previous = Files.newDirectoryStream(output, "*.spv")) {
            for (Path path : previous) {
                if (!kernels.contains(path) && Files.isRegularFile(path)) Files.delete(path);
            }
        }
    }
}
