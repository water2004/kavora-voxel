package dev.voxel.vk;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import dev.voxel.shader.spi.ShaderFrame;
import dev.voxel.terrain.SceneCapture.Layers;
import dev.voxel.world.WorldInputs;
import java.util.ArrayList;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/** Link pack imports once. Only game views and the current allocation are borrowed per frame. */
final class SceneBindings {
    private record Texture(int slot,Function<Layers,GpuTextureView> read,boolean depth,long sampler) {}
    private record Region(int slot,int offset,int bytes) {}
    private final ArrayList<Texture> textures=new ArrayList<>();
    private final ArrayList<Region> regions=new ArrayList<>();
    private final PackResources resources;
    private final PackSpec spec;

    SceneBindings(PackSpec spec,PackResources resources,WorldInputs world,int local,int surface,int end) {
        this.spec=spec;
        this.resources=resources;
        texture(Input.color,l -> null,false,"linear");
        texture(Input.depth,l -> null,true,"nearest");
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
        if (spec.reads(input)) textures.add(new Texture(spec.slot(input),reader,depth,resources.sampler(sampler)));
    }

    private static long view(GpuTextureView texture) {
        return ((VulkanGpuTextureView)texture).vkImageView();
    }

    void bind(MemoryStack stack,VkWriteDescriptorSet.Buffer sets,ShaderFrame.Inputs out,
              RenderTarget target,Layers layers,long world) {
        long color=view(target.getColorTextureView()),depth=view(target.getDepthTextureView());
        for (var t:textures) {
            var selected=t.read.apply(layers);
            long image=selected!=null ? view(selected) : t.depth ? depth : color;
            PackResources.image(stack,sets.get(t.slot),image,t.sampler);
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
