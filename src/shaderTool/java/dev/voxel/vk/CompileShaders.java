package dev.voxel.vk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compute_shader;

/** Bake the graph and descriptor layouts together. Scene programs retain only
 * the includes that RenderPearl resolves against the installed game. */
final class CompileShaders {
    static void compile(RenderLayout spec, BatchProgram batch, Path out) throws IOException {
        new GraphPlan(spec);
        var base=new ShaderSources(spec,false);
        var indexed=new ShaderSources(spec,true);
        Path modules=Files.createDirectories(out.resolve("spirv"));
        var layouts=new LinkedHashMap<String,Program.Binding[]>();
        try (var compiler=new ShaderCompiler()) {
            var seen=new HashSet<String>();
            if (batch!=null) for (var kernel:batch.kernels()) {
                String file=kernel.shader();
                if (!seen.add(file)) continue;
                var target=modules.resolve(file+".spv");
                Files.createDirectories(target.getParent());
                Files.write(target,compiler.compile(file,base.batch(file),shaderc_compute_shader));
            }
            String file="interpolate.comp";
            Files.write(modules.resolve(file+".spv"),compiler.compile(file,
                    Files.readString(spec.file("programs/"+file)),shaderc_compute_shader));

            for (var pass:spec.steps) if (pass.program!=null) {
                // A stage with no surviving indexed descriptors is portable as-is.
                // Compile a separate fallback only for passes that use the table.
                if (emit(spec,pass,compiler,indexed,modules,layouts,true))
                    emit(spec,pass,compiler,base,modules,layouts,false);
            }
        }
        Files.writeString(modules.resolve("layouts.json"),RenderLayout.JSON.toJson(layouts));
        try (var files=Files.list(spec.file("programs/scene"))) {
            var scene=Files.createDirectories(out.resolve("programs/scene"));
            for (var path:files.toList()) {
                String file=path.getFileName().toString();
                if (file.endsWith(".vsh") || file.endsWith(".fsh"))
                    Files.writeString(scene.resolve(file),base.scene("scene/"+file));
            }
        }
    }

    private static boolean emit(RenderLayout spec, Pass pass, ShaderCompiler compiler, ShaderSources shaders,
                                Path modules, Map<String,Program.Binding[]> layouts, boolean allowIndexed) throws IOException {
        var bindings=new ProgramBindings(spec,pass,allowIndexed);
        var code=new LinkedHashMap<Program.Stage,byte[]>();
        for (var stage:shaders.program(pass)) {
            var data=compiler.compile(stage);
            var buffer=MemoryUtil.memAlloc(data.length);
            try {
                bindings.read(buffer.put(data).flip(),stage.stage().flag);
            } finally {
                MemoryUtil.memFree(buffer);
            }
            code.put(stage.stage(),data);
        }
        String name=pass.name+(bindings.indexed?".indexed":"");
        layouts.put(name,bindings.finish());
        for (var stage:code.entrySet())
            Files.write(modules.resolve(name+"."+stage.getKey()+".spv"),stage.getValue());
        return bindings.indexed;
    }
}
