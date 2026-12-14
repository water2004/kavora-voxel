package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.mixin.BlockAtlasAccess;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import net.caffeinemc.mods.sodium.api.texture.SpriteUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.data.AtlasIds;
import org.lwjgl.system.MemoryUtil;

/** A spatial index over live block sprites. No pixel copies or assumptions
 *  about pack resolution, namespaces, frame sizes or relative placement. */
final class LabAtlas implements AutoCloseable {
    private GpuTextureView atlas;
    private final List<TextureAtlasSprite> animated = new ArrayList<>();
    GpuTextureView index;

    void prepare() {
        if (!LabMipmaps.ENABLED) return;
        var blocks = Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        if (blocks.getTextureView()!=atlas) {
            close();
            atlas = blocks.getTextureView();
            var sprites = ((BlockAtlasAccess)blocks).voxel$sprites();
            var maps = new ArrayList<Pair>();
            sprites.forEach((id,base) -> {
                var n = sprites.get(id.withSuffix("_n"));
                var s = sprites.get(id.withSuffix("_s"));
                if (n!=null || s!=null) {
                    maps.add(new Pair(base,n,s));
                    track(base);
                    track(n);
                    track(s);
                }
            });
            if (!maps.isEmpty()) build(maps);
        }
        for (var sprite : animated) SpriteUtil.INSTANCE.markSpriteActive(sprite);
    }

    private void track(TextureAtlasSprite sprite) {
        if (sprite!=null && sprite.contents().isAnimated()) animated.add(sprite);
    }

    private record Pair(TextureAtlasSprite base, TextureAtlasSprite normal, TextureAtlasSprite specular) {}

    private static void rect(FloatBuffer buffer, TextureAtlasSprite sprite, int w, int h) {
        if (sprite==null) buffer.put(0).put(0).put(0).put(0);
        else buffer.put(Math.round(sprite.getU0()*w)).put(Math.round(sprite.getV0()*h))
                .put(sprite.contents().width()).put(sprite.contents().height());
    }

    private void build(List<Pair> maps) {
        int w = atlas.texture().getWidth(0), h = atlas.texture().getHeight(0);
        int step = Math.max(1,(int)Math.sqrt((double)w*h/maps.size()));
        int cols = Math.ceilDiv(w,step), rows = Math.ceilDiv(h,step);
        var tiles = new ArrayList<List<Pair>>(cols*rows);
        for (int i=0; i<cols*rows; ++i) tiles.add(new ArrayList<>());
        int texels = 1+tiles.size();
        for (Pair pair : maps) {
            var b = pair.base;
            int x = Math.round(b.getU0()*w), y = Math.round(b.getV0()*h);
            int lastX = (x+b.contents().width()-1)/step, lastY = (y+b.contents().height()-1)/step;
            for (int v=y/step; v<=lastY; v++) for (int u=x/step; u<=lastX; u++) {
                tiles.get(u+v*cols).add(pair);
                texels+=3;
            }
        }
        int width = (int)Math.ceil(Math.sqrt(texels)), height = Math.ceilDiv(texels,width);
        var bytes = MemoryUtil.memCalloc(Math.multiplyExact(width*height,16));
        try {
            FloatBuffer table = bytes.asFloatBuffer();
            table.put(step).put(cols).put(w).put(h);
            int start = 1+tiles.size();
            for (var tile : tiles) {
                table.put(start).put(tile.size()).put(0).put(0);
                start+=3*tile.size();
            }
            for (var tile : tiles) for (Pair pair : tile) {
                rect(table,pair.base,w,h);
                rect(table,pair.normal,w,h);
                rect(table,pair.specular,w,h);
            }
            var device = RenderSystem.getDevice();
            var image = device.createTexture("LabPBR sprite index",GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA32_FLOAT,width,height,1,1);
            try {
                device.createCommandEncoder().writeToTexture(image,bytes,0,0,0,0,width,height);
                index = device.createTextureView(image);
                com.mojang.logging.LogUtils.getLogger().info("LabPBR: {} block materials on {}x{} atlas, {} animation(s), {} index bytes",
                        maps.size(),w,h,animated.size(),bytes.capacity());
            } catch (Throwable t) {
                image.close();
                throw t;
            }
        } finally {
            MemoryUtil.memFree(bytes);
        }
    }

    @Override public void close() {
        if (index!=null) {
            var texture = index.texture();
            index.close();
            texture.close();
            index = null;
        }
        animated.clear();
        atlas = null;
    }
}
