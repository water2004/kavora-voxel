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
import dev.voxel.vk.SceneSpec;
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

    private static final String PARAMETERS="SceneParameters";
    private static final BindGroupLayout LAYOUT=BindGroupLayout.builder()
            .withUniform(PARAMETERS,UniformType.UNIFORM_BUFFER).build();
    private static boolean usesParameters;
    private static GpuBufferSlice parameters;

    public static void endFrame() { parameters=null; }

    /** One slice shared by the original draws and all of their replays. */
    public static void upload(ByteBuffer data) {
        var device=RenderSystem.getDevice();
        parameters=device.createCommandEncoder().transientMemory().uploadStaging(data,
                device.getDeviceInfo().limits().minUniformOffsetAlignment(),GpuBuffer.USAGE_UNIFORM);
    }

    static void bind(RenderPass pass) {
        if (parameters!=null) pass.setUniform(PARAMETERS,parameters);
    }

    static RenderPipeline build(RenderPipeline.Builder builder) {
        if (usesParameters) builder.withBindGroupLayout(LAYOUT);
        return builder.build();
    }

    public static void install(SceneSpec spec,boolean hasParameters) {
        usesParameters=hasParameters;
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

    public static void retire() {
        for (var entry:entries) {
            var compiled=entry.owner.remove(entry.pipeline);
            if (compiled!=null) compiled.close();
        }
        entries.clear();
        programs.clear();
        usesParameters=false;
        endFrame();
        if (targets!=null) targets.close();
        targets=null;
        Surface.install(null);
    }
}
