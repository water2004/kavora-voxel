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
        Files.write(output.resolve("shadow.rg8"), ShadowNoise.generate());
        var kernels = new HashSet<Path>();
        try (var compiler = new ShaderCompiler()) {
            for (var op : CloudModel.Op.values()) {
                String name=op.shader();
                Path target=output.resolve("inference_"+name+".spv");
                if(kernels.add(target)) Files.write(target,compiler.compile(name+".comp",Pass.inference(source,name),
                        org.lwjgl.util.shaderc.Shaderc.shaderc_compute_shader));
            }
            for (Pass pass : Pass.ORDER) {
                if (pass.inference() || pass == Pass.RAY_BUILD) continue;
                if (pass == Pass.SURFACES) {
                    for (String file : new String[]{"surface.vert","surface.frag"}) {
                        var code = compiler.compile(file, Files.readString(source.resolve(file))
                                .replace("#include \"lab_sample.glsl\"", Files.readString(source.resolve("lab_sample.glsl"))),
                                org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_infer_from_source);
                        kernels.add(Files.write(output.resolve(file + ".spv"), code));
                    }
                    continue;
                }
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
