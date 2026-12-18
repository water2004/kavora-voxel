package dev.voxel.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.util.shaderc.Shaderc.*;

final class ShaderCompiler implements AutoCloseable {
    private final long compiler = shaderc_compiler_initialize();
    private final long options = shaderc_compile_options_initialize();

    ShaderCompiler() {
        if (compiler == 0 || options == 0) {
            close();
            throw new IllegalStateException("Failed to start shaderc");
        }
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
        shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
    }

    byte[] compile(ShaderSources.Source source) {
        return compile(source.file(),source.text(),switch (source.stage()) {
            case compute -> shaderc_compute_shader;
            case vertex -> shaderc_vertex_shader;
            case fragment -> shaderc_fragment_shader;
        });
    }

    byte[] compile(String file, String source, int type) {
        // Expanded includes can exceed the size of LWJGL's thread-local stack.
        var glsl = MemoryUtil.memUTF8(source, false);
        long spv = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            spv = shaderc_compile_into_spv(compiler, glsl, type,
                    s.UTF8(file), s.UTF8("main"), options);
            if (spv == 0) throw new IllegalStateException("shaderc returned null for " + file);
            if (shaderc_result_get_compilation_status(spv) != shaderc_compilation_status_success) {
                throw new IllegalArgumentException(file + " " + shaderc_result_get_error_message(spv));
            }
            var code = shaderc_result_get_bytes(spv);
            byte[] bytes = new byte[code.remaining()];
            code.get(bytes);
            return bytes;
        } finally {
            if (spv != 0) shaderc_result_release(spv);
            MemoryUtil.memFree(glsl);
        }
    }

    @Override public void close() {
        if (options != 0) shaderc_compile_options_release(options);
        if (compiler != 0) shaderc_compiler_release(compiler);
    }
}
