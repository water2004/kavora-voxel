package dev.voxel.vk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Compile the exact sources used by the client. No Vulkan device required. */
public final class CompileShaders {
    public static void main(String[] args) throws IOException {
        Path source = Path.of(args[0]);
        Path output = Files.createDirectories(Path.of(args[1]));
        try (var compiler = new ShaderCompiler()) {
            for (Pass pass : Pass.ORDER) {
                byte[] code = compiler.compile(pass, pass.load(source));
                Files.write(output.resolve(pass.name + ".spv"), code);
            }
        }
    }
}
