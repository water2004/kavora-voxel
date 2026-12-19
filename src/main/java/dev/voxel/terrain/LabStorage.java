package dev.voxel.terrain;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import net.minecraft.resources.Identifier;

/** Lossless plane packing. A single hardware-filterable RGBA tile can hold
 * independent maps with matching extents. Each map still generates its own
 * mip chain before the channels are interleaved. */
final class LabStorage {
    private int width, height, level;
    private List<LabCache.Band> data=List.of();

    // The shader uses two bits per swizzle, a four-bit live component mask
    // and the last valid mip. Zero denotes a game-owned animation instead.
    static final class Map {
        final int width, height, constants, mask;
        int x, y, layout;

        Map(NativeImage image, int level) {
            width=image.getWidth();
            height=image.getHeight();
            var pixels=image.getPixelBytes().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            int first=pixels.get(0), changes=0;
            while (pixels.hasRemaining() && changes!=-1) changes|=first^pixels.get();
            int active=0;
            for (int c=0;c<4;c++) if ((changes & (255<<(8*c)))!=0) active|=1<<c;
            mask=active;
            constants=first;
            layout=1<<24 | Math.min(level,Integer.numberOfTrailingZeros(width|height))<<16 | mask<<8;
        }

        int lastLevel() { return layout>>16&255; }
    }

    private record Key(LabMipmaps role,int width,int height,String hash) {}
    private record Source(Key key,Map map,NativeImage image) {}

    static final class Builder {
        private final int level;
        private final LinkedHashMap<Key,Source> sources=new LinkedHashMap<>();
        private long unpacked;

        Builder(int level) { this.level=level; }

        Map add(LabMipmaps role, NativeImage image) {
            var hash=digest();
            hash.update(image.getPixelBytes());
            var key=new Key(role,image.getWidth(),image.getHeight(),HexFormat.of().formatHex(hash.digest()));
            var result=sources.computeIfAbsent(key,k -> new Source(k,new Map(image,level),image));
            unpacked+=bytes(key.width,key.height,result.map.lastLevel());
            return result.map;
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static long bytes(int width,int height,int level) {
        long size=0;
        for (int i=0;i<=level;i++) size+=4L*(width>>i)*(height>>i);
        return size;
    }

    private static final class Tile {
        final int w,h;
        final List<Source> sources=new ArrayList<>();
        int used,x,y;

        Tile(int w,int h) { this.w=w; this.h=h; }

        void add(Source source) {
            var map=source.map;
            for (int c=0;c<4;c++) {
                if ((map.mask & (1<<c))!=0) map.layout|=(used++)<<(2*c);
            }
            sources.add(source);
        }

        void place(int x,int y) {
            this.x=x;
            this.y=y;
            for (var s:sources) {
                s.map.x=x;
                s.map.y=y;
            }
        }
    }

    // First fit decreasing, separately for every resolution. Queueing by remaining
    // channel count keeps even large packs linear after sorting.
    private static List<Tile> tiles(Collection<Source> sources) {
        var tiles=new ArrayList<Tile>();
        var open=new HashMap<Long,Tile[]>();
        var order=new ArrayList<>(sources);
        order.sort(Comparator.comparingInt((Source s) -> Integer.bitCount(s.map.mask)).reversed());
        for (var s:order) {
            int count=Integer.bitCount(s.map.mask);
            if (count==0) continue;
            int w=s.map.width,h=s.map.height;
            var free=open.computeIfAbsent((long)w<<32 | h,k -> new Tile[4]);
            Tile tile=null;
            for (int i=count;i<4;i++) if (free[i]!=null) {
                tile=free[i];
                free[i]=null;
                break;
            }
            if (tile==null) {
                tile=new Tile(w,h);
                tiles.add(tile);
            }
            tile.add(s);
            if (tile.used<4) free[4-tile.used]=tile;
        }
        tiles.sort(Comparator.comparingInt((Tile t) -> t.h).thenComparingInt(t -> t.w).reversed());
        return tiles;
    }

    private static int align(int n,int alignment) { return Math.ceilDiv(n,alignment)*alignment; }

    private int arrange(List<Tile> tiles,int stride,int alignment) {
        int x=0,y=0,row=0;
        for (var tile:tiles) {
            if (x+tile.w>stride) {
                y+=row;
                x=row=0;
            }
            tile.place(x,y);
            x+=align(tile.w,alignment);
            row=Math.max(row,align(tile.h,alignment));
        }
        return y+row;
    }

    void build(Identifier atlas,Builder builder,int limit) {
        var tiles=tiles(builder.sources.values());
        if (tiles.isEmpty()) return;
        long area=0;
        int widest=0;
        for (var tile:tiles) {
            area+=(long)tile.w*tile.h;
            widest=Math.max(widest,tile.w);
            level=Math.max(level,tile.sources.getFirst().map.lastLevel());
        }
        int alignment=1<<level;
        width=Math.min(limit,align(Math.max(widest,(int)Math.ceil(Math.sqrt(area))),alignment));
        height=arrange(tiles,width,alignment);
        if (height>limit) {
            width=limit;
            height=arrange(tiles,width,alignment);
        }
        if (widest>limit || height>limit) throw new IllegalArgumentException(
                "LabPBR atlas "+atlas+" requires "+Math.max(widest,width)+"x"+height+", GPU limit "+limit);
        // The cache contains pixels only. Never load addresses or sizes from disk.
        var hash=digest();
        hash.update((byte)level);
        for (var t:tiles) for (var s:t.sources) {
            hash.update(s.key.hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            hash.update(ByteBuffer.allocate(24).putInt(s.key.role.ordinal()).putInt(t.x).putInt(t.y)
                    .putInt(t.w).putInt(t.h).putInt(s.map.layout).array());
        }
        var cache=new LabCache(atlas,hash.digest(),width,height,level);
        data=cache.read();
        boolean hit=data!=null;
        if (!hit) {
            data=cache.encode((mip,y,h,output) -> {
                for (var t:tiles) {
                    if ((t.y>>mip)>=y+h) break;
                    if (((t.y+t.h)>>mip)<=y) continue;
                    for (var source:t.sources) write(source,mip,width>>mip,y,h,output);
                }
            });
            cache.save(data);
        }
        com.mojang.logging.LogUtils.getLogger().info(
                "LabPBR storage {}: {} unique maps in {} tiles, {}x{}x{}, {} -> {} bytes, cache {}",
                atlas,builder.sources.size(),tiles.size(),width,height,level,builder.unpacked,
                bytes(width,height,level),hit ? "hit" : "built");
    }

    private static void write(Source s,int mip,int stride,int y,int rows,byte[] out) {
        var map=s.map;
        if (mip>map.lastLevel()) return;
        var levels=s.key.role.extend(new NativeImage[]{s.image},mip);
        try {
            var image=levels[mip];
            var src=image.getPixelBytes();
            int top=(map.y>>mip)-y, w=image.getWidth();
            for (int c=0;c<4;c++) {
                if ((map.mask & (1<<c))==0) continue;
                int lane=map.layout>>(2*c)&3;
                for (int row=Math.max(0,-top);row<Math.min(image.getHeight(),rows-top);row++) {
                    int i=row*w*4+c;
                    int j=((row+top)*stride+(map.x>>mip))*4+lane;
                    for (int x=0;x<w;x++,i+=4,j+=4) out[j]=src.get(i);
                }
            }
        } finally {
            for (int i=1;i<levels.length;i++) levels[i].close();
        }
    }

    GpuTextureView upload() {
        if (data.isEmpty()) return null;
        var device=RenderSystem.getDevice();
        var texture=device.createTexture("LabPBR planes",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA8_UNORM,width,height,1,level+1);
        try {
            var encoder=device.createCommandEncoder();
            byte[] scratch=new byte[data.stream().mapToInt(b -> 4*(width>>b.mip())*b.rows()).max().orElseThrow()];
            for (var band:data) {
                int w=width>>band.mip();
                try (var stage=encoder.transientMemory().allocateStaging(4L*w*band.rows(),4,GpuBuffer.USAGE_COPY_SRC)) {
                    band.decode(stage.data(),scratch);
                    encoder.copyBufferToTexture(stage.slice(),0,0,w,band.rows(),texture,0,band.y(),w,band.rows(),band.mip(),0);
                }
            }
            return device.createTextureView(texture);
        } catch (Throwable t) {
            texture.close();
            throw t;
        }
    }
}
