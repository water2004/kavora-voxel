package dev.kavora.shaders.terrain;

import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.PreparedRenderType.Texture;

/** Resolve requested sampler names on the prepared draw, including batches
 * outside the frustum. Handles are local to one frame, zero denotes absent. */
final class ModelTextures {
    final List<TextureViewAndSampler> views=new ArrayList<>();
    private final HashMap<TextureViewAndSampler,Integer> handles=new HashMap<>();
    private final String[] channels;
    private final boolean companions;
    private final Terrain terrain=SceneCapture.INSTANCE.terrain;
    int limit;
    private boolean warned;

    ModelTextures(String[] channels) {
        this.channels=channels;
        companions=LabMipmaps.ENABLED && java.util.Arrays.stream(channels).anyMatch(name->name.startsWith("u_Lab"));
    }

    void clear() {
        views.clear();
        handles.clear();
    }

    int bytes() { return Integer.BYTES*channels.length; }

    // Companion maps are optional even for a compute-only pack. Resolve
    // once per batch, before writing the first record, outside render passes.
    void request(PreparedRenderType material) {
        if (!companions || limit==0 || material==null) return;
        var base=find(material.textures(),"Sampler0");
        if (base!=null) terrain.actors.request(base.textureView());
    }

    void prepare() {
        if (companions && limit>0) terrain.prepareMaterials();
    }

    void write(ByteBuffer record,PreparedRenderType material) {
        var textures=material==null || limit==0 ? List.<Texture>of() : material.textures();
        List<Texture> lab=List.of();
        if (companions) {
            var base=find(textures,"Sampler0");
            if (base!=null) lab=terrain.actors.companions(base.textureView());
        }
        for (String channel:channels) {
            var t=find(textures,channel);
            if (t==null) t=find(lab,channel);
            record.putInt(t==null?0:handle(t));
        }
    }

    private static Texture find(List<Texture> textures,String name) {
        for (var t:textures) if (name.equals(t.name())) return t;
        return null;
    }

    private int handle(Texture t) {
        var view=t.textureView();
        if (view==null || view.isClosed() || t.sampler()==null || t.sampler().isClosed()) return 0;
        var texture=view.texture();
        if (texture.isClosed() || (texture.usage()&GpuTexture.USAGE_TEXTURE_BINDING)==0 ||
                (texture.usage()&GpuTexture.USAGE_CUBEMAP_COMPATIBLE)!=0) return 0;
        var format=texture.getFormat();
        if (!format.hasColorAspect() || format.name().endsWith("_UINT") || format.name().endsWith("_SINT")) return 0;
        var key=new TextureViewAndSampler(view,t.sampler());
        var existing=handles.get(key);
        if (existing!=null) return existing;
        if (views.size()==limit) {
            if (!warned) dev.kavora.shaders.KavoraShaders.LOG.warn("Model texture descriptor limit ({}) reached, returning missing handles",limit);
            warned=true;
            return 0;
        }
        views.add(key);
        handles.put(key,views.size());
        return views.size();
    }
}
