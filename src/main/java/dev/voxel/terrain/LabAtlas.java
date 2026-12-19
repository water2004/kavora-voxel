package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.mixin.BlockAtlasAccess;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import net.caffeinemc.mods.sodium.api.texture.SpriteUtil;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.lwjgl.system.MemoryUtil;

/** Render-thread views of the stitched albedo, packed planes and their shared UV index. */
final class LabAtlas implements AutoCloseable {
    private static final int ENTRY_SIZE=5; // base, normal, specular, relief, plane selectors
    GpuTextureView atlas;
    private final List<TextureAtlasSprite> animated = new ArrayList<>();
    GpuTextureView index;
    private GpuTextureView planes;

    GpuTextureView planes() { return planes!=null ? planes : atlas; }

    void prepare(TextureAtlas blocks) {
        if (blocks.getTextureView()!=atlas) {
            close();
            atlas = blocks.getTextureView();
            var sprites = ((BlockAtlasAccess)blocks).voxel$sprites();
            var maps = new ArrayList<Pair>();
            for (var base:sprites.values()) {
                var material=LabMaterial.of(base.contents());
                if (material.index()==0) continue;
                track(base);
                var n=material.normal;
                var s=material.specular;
                var normal=n==null || n.live()==null ? null : sprites.get(n.live());
                var specular=s==null || s.live()==null ? null : sprites.get(s.live());
                track(normal);
                track(specular);
                maps.add(new Pair(base,normal,specular,material));
            }
            if (!maps.isEmpty()) {
                planes=maps.getFirst().material.storage.upload();
                build(maps);
            }
        }
        animate();
    }

    void emptyIndex() {
        if (index==null) build(List.of());
    }

    void animate() {
        for (var sprite : animated) SpriteUtil.INSTANCE.markSpriteActive(sprite);
    }

    private void track(TextureAtlasSprite sprite) {
        if (sprite!=null && sprite.contents().isAnimated()) animated.add(sprite);
    }

    private record Pair(TextureAtlasSprite base, TextureAtlasSprite normal, TextureAtlasSprite specular, LabMaterial material) {}

    private static void rect(IntBuffer buffer, TextureAtlasSprite sprite, int w, int h) {
        if (sprite==null) buffer.put(0).put(0).put(0).put(0);
        else buffer.put(Math.round(sprite.getU0()*w)).put(Math.round(sprite.getV0()*h))
                .put(sprite.contents().width()).put(sprite.contents().height());
    }

    private static void channel(IntBuffer buffer, LabMaterial.MapData source, TextureAtlasSprite live, int w,int h) {
        if (source==null || source.stored()==null) rect(buffer,live,w,h);
        else {
            var map=source.stored();
            buffer.put(map.x).put(map.y).put(map.width).put(map.height);
        }
    }

    private static void selectors(IntBuffer buffer, LabMaterial.MapData source) {
        var map=source==null ? null : source.stored();
        if (map==null) buffer.put(0).put(0);
        else buffer.put(map.layout).put(map.constants);
    }

    // The root contains one address per tile. Only tiles crossed by a
    // sprite boundary need children. Each child group is one RGBA texel.
    private static void insert(IntArrayList cells,int at,int size,int x,int y,int x1,int y1,int id) {
        if (x>=size || y>=size || x1<=0 || y1<=0) return;
        if (x<=0 && y<=0 && x1>=size && y1>=size) {
            cells.set(at,id);
            return;
        }
        int child=-cells.getInt(at);
        if (child==0) {
            child=cells.size();
            for (int i=0; i<4; ++i) cells.add(0);
            cells.set(at,-child);
        }
        int half=size/2;
        for (int i=0; i<4; ++i) {
            int u=(i&1)*half,v=(i>>1)*half;
            insert(cells,child+i,half,x-u,y-v,x1-u,y1-v,id);
        }
    }

    private void build(List<Pair> maps) {
        int w=atlas.texture().getWidth(0), h=atlas.texture().getHeight(0);
        int tile=Integer.highestOneBit(Math.max(1,(int)Math.sqrt((double)w*h/Math.max(1,maps.size()))));
        int cols=Math.ceilDiv(w,tile), rows=Math.ceilDiv(h,tile);
        var cells=new IntArrayList();
        cells.size(Math.ceilDiv(cols*rows,4)*4);
        int last=0;
        for (var pair:maps) {
            var b=pair.base;
            int x=Math.round(b.getU0()*w), y=Math.round(b.getV0()*h);
            int x1=x+b.contents().width(), y1=y+b.contents().height();
            for (int v=y/tile; v*tile<y1; v++) for (int u=x/tile; u*tile<x1; u++) {
                insert(cells,u+v*cols,tile,x-u*tile,y-v*tile,x1-u*tile,y1-v*tile,pair.material.index());
            }
            last=Math.max(last,pair.material.index());
        }
        // Addresses are in RGBA texels. Slot zero denotes an unpaired sprite.
        int directory=1+last*ENTRY_SIZE;
        int texels=directory+cells.size()/4;
        int width=Integer.highestOneBit((int)Math.sqrt(texels))*2;
        int height=Math.ceilDiv(texels,width);
        var bytes=MemoryUtil.memCalloc(Math.multiplyExact(width*height,16));
        try {
            IntBuffer table=bytes.asIntBuffer();
            table.put(tile).put(cols).put(directory).put(0);
            for (var pair:maps) {
                table.position(4*(1+(pair.material.index()-1)*ENTRY_SIZE));
                rect(table,pair.base,w,h);
                var material=pair.material;
                channel(table,material.normal,pair.normal,w,h);
                channel(table,material.specular,pair.specular,w,h);
                var grid=material.relief;
                if (grid!=null) table.put(grid.columns()).put(grid.rows()).put(grid.top()).put(grid.bottom());
                else table.position(table.position()+4);
                selectors(table,material.normal);
                selectors(table,material.specular);
            }
            table.position(directory*4).put(cells.elements(),0,cells.size());
            var device = RenderSystem.getDevice();
            var image = device.createTexture("LabPBR sprite index",GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA32_UINT,width,height,1,1);
            try {
                var encoder=device.createCommandEncoder();
                var upload=encoder.transientMemory().uploadStaging(bytes,16,GpuBuffer.USAGE_COPY_SRC);
                encoder.copyBufferToTexture(upload,0,0,width,height,image,0,0,width,height,0,0);
                index = device.createTextureView(image);
                com.mojang.logging.LogUtils.getLogger().info("LabPBR: {} materials on {}x{} atlas, {} animation(s), {} index bytes",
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
        if (planes!=null) {
            var texture=planes.texture();
            planes.close();
            texture.close();
            planes=null;
        }
        animated.clear();
        atlas = null;
    }
}
