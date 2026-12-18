package dev.kavora.shaders.vk;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import dev.kavora.shaders.shader.spi.ShaderFrame;
import dev.kavora.shaders.terrain.SceneCapture.Layers;
import dev.kavora.shaders.world.WorldInputs;
import java.util.ArrayList;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/** Link pack imports once. Only game views and the current allocation are borrowed per frame. */
final class SceneBindings {
    private record Texture(Input input,int slot,Function<Layers,GpuTextureView> read,long sampler,
                           String valid,long empty) {}
    private record Region(int slot,int offset,int bytes) {}
    private final ArrayList<Texture> textures=new ArrayList<>();
    private final ArrayList<Region> regions=new ArrayList<>();
    private final PackResources resources;
    private final PackSpec spec;

    SceneBindings(PackSpec spec,PackResources resources,WorldInputs world,int local,int surface,int end) {
        this.spec=spec;
        this.resources=resources;
        texture(Input.opaqueColor,Layers::opaqueColor,false,"linear");
        texture(Input.opaqueDepth,Layers::opaqueDepth,true,"nearest");
        texture(Input.forwardColor,Layers::forwardColor,false,"nearest");
        texture(Input.forwardDepth,Layers::forwardDepth,true,"nearest");
        texture(Input.handColor,Layers::handColor,false,"nearest");
        texture(Input.handDepth,Layers::handDepth,true,"nearest");
        texture(Input.actorDepth,Layers::actorDepth,true,"nearest");
        texture(Input.labIndex,Layers::labIndex,false,"nearest");
        texture(Input.atlas,l -> Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS)
            .getTextureView(),false,"mipmapped");
        if (spec.reads(Input.distant)) regions.add(new Region(spec.slot(Input.distant),local,surface-local));
        if (spec.reads(Input.models)) regions.add(new Region(spec.slot(Input.models),surface,end-surface));
        for (var input:spec.imports.keySet()) {
            var range=world.range(input);
            if (range!=null) regions.add(new Region(spec.slot(input),range.offset(),range.bytes()));
            if (input.path().startsWith("attachment.")) {
                String name=input.path().substring("attachment.".length());
                texture(input,l -> l.attachments()==null ? null : l.attachments().view(name),false,"nearest");
            }
            if (input.path().startsWith("texture:")) {
                var id=Identifier.parse(input.path().substring("texture:".length()));
                texture(input,l -> Minecraft.getInstance().getTextureManager().getTexture(id).getTextureView(),false,"mipmapped");
            }
        }
    }

    private void texture(Input input,Function<Layers,GpuTextureView> reader,boolean depth,String sampler) {
        if (!spec.reads(input)) return;
        var def=spec.data.imports.values().stream().filter(i->i.source().equals(input.path())).findFirst().orElseThrow();
        long empty=0;
        if (def.missing()==PackSpec.Missing.zero) {
            var format=depth?PackSpec.Format.depth32f:PackSpec.Format.rgba8;
            if (input==Input.labIndex) format=PackSpec.Format.r32f;
            if (input.path().startsWith("attachment."))
                format=PackSpec.Format.valueOf(spec.capture.attachments.get(input.path().substring(11)).format());
            empty=resources.zero(format,false).view();
        }
        textures.add(new Texture(input,spec.slot(input),reader,resources.sampler(sampler),def.valid(),empty));
    }

    void observe(Layers layers,Expressions vars) {
        for (var t:textures) if (t.valid!=null) vars.set(t.valid,t.read.apply(layers)!=null);
    }

    private static long view(GpuTextureView texture) {
        return ((VulkanGpuTextureView)texture).vkImageView();
    }

    void bind(MemoryStack stack,VkWriteDescriptorSet.Buffer sets,ShaderFrame.Inputs out,
              RenderTarget target,Layers layers,long world) {
        if (spec.reads(Input.color)) PackResources.image(stack,sets.get(spec.slot(Input.color)),
                view(target.getColorTextureView()),resources.sampler("linear"));
        if (spec.reads(Input.depth)) PackResources.image(stack,sets.get(spec.slot(Input.depth)),
                view(target.getDepthTextureView()),resources.sampler("nearest"));
        for (var t:textures) {
            var selected=t.read.apply(layers);
            long image=selected==null?t.empty:view(selected);
            // A scheduled draw can still supply this binding. Required views
            // are checked at the first actual consumer, after rebinding.
            var set=sets.get(t.slot);
            if (image==0) set.descriptorType(-1);
            else PackResources.image(stack,set,image,t.sampler);
        }
        for (var r:regions) PackResources.buffer(stack,sets.get(r.slot),world,r.offset,r.bytes);
        if (out!=null) {
            storage(stack,sets,Input.frameDepth,out.depth());
            storage(stack,sets,Input.motion,out.motion());
            storage(stack,sets,Input.hdr,out.hdr());
            storage(stack,sets,Input.reactive,out.reactive());
        }
    }

    private void storage(MemoryStack s,VkWriteDescriptorSet.Buffer sets,Input id,long view) {
        if (spec.reads(id)) PackResources.image(s,sets.get(spec.slot(id)),view,0);
    }
}
