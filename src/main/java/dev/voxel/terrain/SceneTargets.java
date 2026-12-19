package dev.voxel.terrain;

import dev.voxel.vk.SceneSpec.Stage;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.vk.SceneSpec;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.joml.Vector4f;

/** The same attachment descriptions drive pipeline creation, allocation and load ops.
 * First use clears a target, later stages can deliberately load an earlier stage's values. */
public final class SceneTargets implements AutoCloseable {
    private static final class Attachment {
        final GpuFormat format;
        final boolean lab;
        boolean hand;
        TextureTarget target;
        boolean written;

        Attachment(SceneSpec.Attachment spec) {
            lab=spec.lab();
            format=switch(spec.format()) {
                case "rgba8" -> GpuFormat.RGBA8_UNORM;
                case "rgba16" -> GpuFormat.RGBA16_UNORM;
                case "rgba16f" -> GpuFormat.RGBA16_FLOAT;
                case "rg16f" -> GpuFormat.RG16_FLOAT;
                case "r32f" -> GpuFormat.R32_FLOAT;
                case "r32ui" -> GpuFormat.R32_UINT;
                case "rgba32f" -> GpuFormat.RGBA32_FLOAT;
                default -> throw new IllegalArgumentException(spec.format());
            };
        }
    }

    final SceneSpec spec;
    final boolean lab;
    private final Map<String,Attachment> targets=new HashMap<>();
    private boolean mapped;

    SceneTargets(SceneSpec spec) {
        this.spec=spec;
        lab=spec.usesLab();
        spec.attachments.forEach((key,value) -> targets.put(key,new Attachment(value)));
        for (var name:spec.targets(Stage.hand)) targets.get(name).hand=true;
    }

    public static void validate(SceneSpec spec) {
        if (spec!=null) for (var stage:Stage.values())
            if (stage.primaryColors+spec.targets(stage).length>ColorTargetState.MAX_COLOR_TARGETS)
                throw new IllegalArgumentException("Too many color attachments for "+stage);
    }

    void begin(RenderTarget frame,boolean lab) {
        if (mapped && !lab) releaseMaterials();
        mapped=lab;
        resize(frame,false);
    }

    void releaseMaterials() {
        mapped=false;
        for (var a:targets.values()) if (a.lab && a.target!=null) {
            a.target.destroyBuffers();
            a.target=null;
            a.written=false;
        }
    }

    void reset() {
        for (var attachment:targets.values()) attachment.written=false;
    }

    void resize(RenderTarget frame,boolean hand) {
        targets.forEach((name,a) -> {
            if (a.hand!=hand) return;
            a.written=false;
            if (a.lab && !mapped) return;
            if (a.target==null) a.target=new TextureTarget(name,frame.width,frame.height,a.format,null);
            else if (a.target.width!=frame.width || a.target.height!=frame.height)
                a.target.resize(frame.width,frame.height);
        });
    }

    void pipeline(RenderPipeline.Builder builder,String[] list,int start,ColorTargetState base,boolean lab) {
        for (String name:list) {
            var a=targets.get(name);
            if (!a.lab || lab) builder.withColorTargetState(start++,
                new ColorTargetState(base.blendFunction(),a.format,base.writeMask()));
        }
    }

    void attach(RenderPassDescriptor.Builder builder,String[] list) {
        for (String name:list) {
            var a=targets.get(name);
            if (a.lab && !mapped) continue;
            builder.withColorAttachment(a.target.getColorTextureView(),
                a.written ? Optional.empty() : Optional.of(new Vector4f(0f)));
            a.written=true;
        }
    }

    public GpuTextureView view(String name) {
        var a=targets.get(name);
        return a.written ? a.target.getColorTextureView() : null;
    }

    @Override public void close() {
        for (var a:targets.values()) if (a.target!=null) a.target.destroyBuffers();
        targets.clear();
    }
}
