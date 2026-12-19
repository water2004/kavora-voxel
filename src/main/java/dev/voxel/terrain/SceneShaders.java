package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import dev.voxel.vk.SceneSpec;
import dev.voxel.vk.SceneSpec.Stage;
import java.util.function.IntFunction;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Render-thread ownership. The compiler only sees immutable sources of its draw. */
public final class SceneShaders {
    private record Entry(Map<RenderPipeline,CompiledRenderPipeline> owner, RenderPipeline pipeline) {}
    static SceneTargets targets;
    private static final ArrayList<Entry> entries = new ArrayList<>();
    private static final Map<Identifier,SceneSpec.Program> programs = new HashMap<>();

    private static final Identifier[] keys = java.util.Arrays.stream(SceneSpec.Stage.values())
        .map(stage -> Identifier.fromNamespaceAndPath("kavora-voxel","scene/"+stage.name())).toArray(Identifier[]::new);

    public static Identifier id(SceneSpec.Stage stage) {
        return keys[stage.ordinal()];
    }

    public static void install(SceneSpec spec) {
        targets=new SceneTargets(spec);
        Surface.install(spec.tags);
        for (var stage:SceneSpec.Stage.values()) {
            var program=spec.program(stage);
            if (program!=null) programs.put(id(stage),program);
        }
    }

    static boolean enabled(SceneSpec.Stage stage) { return programs.containsKey(id(stage)); }

    public static ShaderSource source(RenderPipeline pipeline, ShaderSource game,
                                      Map<RenderPipeline,CompiledRenderPipeline> cache) {
        var key=pipeline.getShaders().get(ShaderType.VERTEX);
        var program=programs.get(key);
        if (program==null || !key.equals(pipeline.getShaders().get(ShaderType.FRAGMENT))) return game;
        entries.add(new Entry(cache,pipeline));
        return new ShaderSource() {
            @Override public String getShader(Identifier id,ShaderType type) {
                return type==ShaderType.VERTEX ? program.vertex() : program.fragment();
            }
            @Override public CachedIncludeSource getInclude(Identifier id) { return game.getInclude(id); }
            @Override public void close() {} // Borrowed game includes are owned by the resource reload.
        };
    }

    public static void cleared(Map<RenderPipeline,CompiledRenderPipeline> owner) {
        entries.removeIf(entry -> entry.owner==owner);
    }

    public static void retire() {
        for (var entry:entries) {
            var compiled=entry.owner.remove(entry.pipeline);
            if (compiled!=null) compiled.close();
        }
        entries.clear();
        programs.clear();
        if (targets!=null) targets.close();
        targets=null;
        Surface.install(null);
    }
}
