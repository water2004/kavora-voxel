package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.mixin.TextureRegistryAccess;
import dev.voxel.mixin.TextureViewAccess;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.PreparedRenderType.Texture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.ReloadableTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;

/** Resolve newly encountered actor views between passes. TextureManager
 *  owns standalone resources. The renderer owns atlas indices and packed maps. */
final class ActorMaterials implements AutoCloseable {
    enum Mode { DISABLED, CLEAR, ATLAS, NORMAL, SPECULAR, BOTH }
    record Inputs(Mode mode, List<Texture> uniforms) {}
    private static final Inputs DISABLED = new Inputs(Mode.DISABLED,List.of());
    private static final Inputs CLEAR = new Inputs(Mode.CLEAR,List.of());
    private final Map<GpuTextureView, Inputs> loaded = new WeakHashMap<>();
    private final Set<GpuTextureView> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<LabAtlas> atlases = new ArrayList<>();

    void request(GpuTextureView view) {
        if (!loaded.containsKey(view)) pending.add(view);
    }

    List<Texture> companions(GpuTextureView view) {
        return loaded.getOrDefault(view,CLEAR).uniforms();
    }

    Inputs select(GpuTextureView view, LabAtlas blocks) {
        if (!SceneShaders.targets.lab || !LabMipmaps.ENABLED) return DISABLED;
        Inputs inputs = loaded.get(view);
        if (inputs == null) pending.add(view);
        else if (inputs != CLEAR) return inputs;
        return blocks.index==null ? DISABLED : CLEAR;
    }

    void prepare(LabAtlas blocks) {
        for (var atlas : atlases) atlas.animate();
        if (pending.isEmpty()) return;
        var registry = ((TextureRegistryAccess)Minecraft.getInstance().getTextureManager()).voxel$textures();
        // Resolve first, as loading a companion can register more textures.
        var found = new IdentityHashMap<GpuTextureView, AbstractTexture>();
        for (var texture : registry.values()) {
            var view = ((TextureViewAccess)texture).voxel$view();
            if (view!=null && pending.contains(view)) found.put(view,texture);
        }
        for (var view : pending) {
            var texture = found.get(view);
            Inputs inputs = CLEAR;
            if (texture instanceof TextureAtlas atlas) {
                var sprites = blocks;
                if (view!=blocks.atlas) {
                    sprites = new LabAtlas();
                    sprites.prepare(atlas);
                    atlases.add(sprites);
                }
                if (sprites.index!=null) {
                    var cache=RenderSystem.getSamplerCache();
                    inputs=new Inputs(Mode.ATLAS,List.of(
                            new Texture("u_LabIndex",sprites.index,cache.getClampToEdge(FilterMode.NEAREST)),
                            new Texture("u_LabPlanes",sprites.planes(),cache.getClampToEdge(FilterMode.NEAREST,true))));
                }
            } else if (texture instanceof ReloadableTexture file) {
                inputs = standalone(file.resourceId());
            }
            loaded.put(view,inputs);
            if (inputs!=CLEAR) blocks.emptyIndex();
        }
        pending.clear();
    }

    private static Inputs standalone(Identifier id) {
        String path=id.getPath();
        if (!path.endsWith(".png")) return CLEAR;
        var client=Minecraft.getInstance();
        var uniforms=new ArrayList<Texture>(2);
        Mode mode=Mode.CLEAR;
        for (String suffix : new String[]{"_n","_s"}) {
            var key=id.withPath(path.substring(0,path.length()-4)+suffix+".png");
            if (client.getResourceManager().getResource(key).isEmpty()) continue;
            var view=client.getTextureManager().getTexture(key).getTextureView();
            boolean normal=suffix.equals("_n");
            uniforms.add(new Texture(normal ? "u_LabNormal" : "u_LabSpecular",view,
                    RenderSystem.getSamplerCache().getClampToEdge(normal ? FilterMode.LINEAR : FilterMode.NEAREST)));
            mode=normal ? Mode.NORMAL : mode==Mode.NORMAL ? Mode.BOTH : Mode.SPECULAR;
        }
        if (mode==Mode.CLEAR) return CLEAR;
        com.mojang.logging.LogUtils.getLogger().info("LabPBR: {} for {}",mode,id);
        return new Inputs(mode,List.copyOf(uniforms));
    }

    @Override public void close() {
        for (var atlas : atlases) atlas.close();
        atlases.clear();
        pending.clear();
        loaded.clear();
    }
}
