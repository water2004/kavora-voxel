package dev.voxel.vk;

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
            var raster=spec.data.raster;
            if (raster!=null) for (String file:new String[]{raster.vertex(),raster.fragment()})
                compiler.compile(file,shaders.surface(file),shaderc_glsl_infer_from_source);
            for (var pass:spec.steps) {
                if (pass.shader!=null) compiler.compile(pass,shaders.compute(pass));
                if (pass.draw!=null) {
                    var d=pass.draw;
                    compiler.compile(d.vertex,shaders.graphics(pass,d.vertex),org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_vertex_shader);
                    compiler.compile(d.fragment,shaders.graphics(pass,d.fragment),org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_fragment_shader);
                }
            }
        }
    }
}
