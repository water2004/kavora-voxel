package dev.kavora.shaders.vk;

import java.io.IOException;
import java.util.HashSet;
import static org.lwjgl.util.shaderc.Shaderc.*;

/** Validate the same GLSL the loader will actually compile, without a GPU. */
public final class CompileShaders {
    static void validate(PackSpec spec,BatchProgram batch) throws IOException {
        new GraphPlan(spec);
        var shaders=new ShaderSources(spec,null);
        try(var compiler=new ShaderCompiler()) {
            if (batch!=null) {
                var seen=new HashSet<String>();
                for (var kernel:batch.kernels()) {
                    String file=kernel.shader();
                    if (seen.add(file)) compiler.compile(file,shaders.batch(file),shaderc_compute_shader);
                }
            }
            for (var pass:spec.steps) if (pass.program!=null) {
                for (var source:shaders.program(pass)) compiler.compile(source);
            }
        }
    }
}
