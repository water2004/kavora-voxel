package dev.voxel.terrain;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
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
    // The cache encoder visits bands in increasing mip order. Keep only
    // the last level so that a large tile spanning bands is filtered once.
    private static final class Source {
        final Key key;
        final Map map;
        final NativeImage base;
        private NativeImage current;
        private int level;

        Source(Key key,Map map,NativeImage image) {
            this.key=key;
            this.map=map;
            current=base=image;
        }

        NativeImage pixels(int mip) {
            while (level<mip) {
                var next=key.role.extend(new NativeImage[]{current},1)[1];
                release();
                current=next;
                level++;
            }
            return current;
        }

        void release() {
            if (current!=base) current.close();
        }
    }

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
        int occupied,x,y;

        Tile(int w,int h) { this.w=w; this.h=h; }

        void add(Source source) {
            var map=source.map;
            // Normal/height maps keep their native lanes, in particular alpha
            // for the inner relief loop. Only specular maps can be swizzled.
            for (int c=0;c<4;c++) {
                if ((map.mask & (1<<c))==0) continue;
                int slot=(occupied & (1<<c))==0 ? c : Integer.numberOfTrailingZeros(~occupied);
                map.layout|=slot<<(2*c);
                occupied|=1<<slot;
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

    // A bucket contains all tiles with the same resolution and free lanes.
    // Place normals first, then fill the smallest compatible holes with specular data.
    private static List<Tile> tiles(Collection<Source> sources) {
        var tiles=new ArrayList<Tile>();
        record Size(int w,int h) {}
        var open=new HashMap<Size,HashMap<Integer,ArrayDeque<Tile>>>();
        var order=new ArrayList<>(sources);
        order.sort(Comparator.comparing((Source s) -> s.key.role)
                .thenComparingInt(s -> -Integer.bitCount(s.map.mask)));
        for (var s:order) {
            int mask=s.map.mask;
            if (mask==0) continue;
            var size=new Size(s.map.width,s.map.height);
            var free=open.computeIfAbsent(size,k -> new HashMap<>());
            int best=0;
            for (var entry:free.entrySet()) {
                int lanes=entry.getKey();
                if (entry.getValue().isEmpty() || Integer.bitCount(lanes)<Integer.bitCount(mask)) continue;
                if (s.key.role==LabMipmaps.NORMAL && (lanes & mask)!=mask) continue;
                if (best==0 || Integer.bitCount(lanes)<Integer.bitCount(best)) best=lanes;
            }
            Tile tile;
            if (best!=0) tile=free.get(best).removeFirst();
            else {
                tile=new Tile(size.w,size.h);
                tiles.add(tile);
            }
            tile.add(s);
            if (tile.occupied!=15) free.computeIfAbsent(15^tile.occupied,k -> new ArrayDeque<>()).addLast(tile);
        }
        tiles.sort(Comparator.comparingInt((Tile t) -> t.h).thenComparingInt(t -> t.w).reversed());
        return tiles;
    }

    private static int align(int n,int alignment) { return Math.ceilDiv(n,alignment)*alignment; }

    private static int arrange(List<Tile> tiles,int stride,int alignment,boolean place) {
        int x=0,y=0,row=0;
        for (var tile:tiles) {
            if (x+tile.w>stride) {
                y+=row;
                x=row=0;
            }
            if (place) tile.place(x,y);
            x+=align(tile.w,alignment);
            row=Math.max(row,align(tile.h,alignment));
        }
        return y+row;
    }

    // Try widths aligned to the common tile pitch. A fractional last tile
    // on every shelf can cost more space than all the packed lanes save.
    private void layout(List<Tile> tiles,int limit) {
        long area=0;
        int widest=0,pitch=0;
        for (var tile:tiles) {
            area+=(long)tile.w*tile.h;
            widest=Math.max(widest,tile.w);
            pitch|=tile.w;
            level=Math.max(level,tile.sources.getFirst().map.lastLevel());
        }
        int alignment=1<<level;
        int step=Math.max(alignment,Integer.lowestOneBit(pitch));
        long best=Long.MAX_VALUE;
        int side=(int)Math.ceil(Math.sqrt(area));
        // Search near square first. Always try the device width before failing.
        for (int stride=align(Math.max(side,widest),step);stride<=limit;stride+=step) {
            int h=arrange(tiles,stride,alignment,false);
            long space=(long)stride*h;
            if (h<=limit && space<best) {
                width=stride;
                best=space;
            }
            if (best==area || (stride>=2L*side && width!=0)) break;
        }
        if (width==0) width=limit;
        height=arrange(tiles,width,alignment,true);
        if (widest>limit || height>limit) throw new IllegalArgumentException(
                "LabPBR requires "+Math.max(widest,width)+"x"+height+", GPU limit "+limit);
    }

    void build(Identifier atlas,Builder builder,int limit) {
        var tiles=tiles(builder.sources.values());
        if (tiles.isEmpty()) return;
        layout(tiles,limit);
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
            try {
                data=cache.encode((mip,y,h,output) -> {
                    for (var t:tiles) {
                        if ((t.y>>mip)>=y+h) break;
                        if (((t.y+t.h)>>mip)<=y) continue;
                        for (var source:t.sources) write(source,mip,width>>mip,y,h,output);
                    }
                });
            } finally {
                builder.sources.values().forEach(Source::release);
            }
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
        var image=s.pixels(mip);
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
    }

    // Each writer owns disjoint mapped bytes and one reusable scratch band.
    // Allocation, flushing and command recording stay on the render thread.
    private void decode(List<GpuBufferSlice.MappedView> staging) {
        int workers=Math.min(data.size(),ForkJoinPool.getCommonPoolParallelism());
        var jobs=new CompletableFuture<?>[workers];
        for (int lane=0;lane<workers;lane++) {
            int start=lane;
            jobs[lane]=CompletableFuture.runAsync(() -> {
                byte[] scratch=new byte[staging.get(start).data().remaining()];
                for (int i=start;i<data.size();i+=workers) {
                    var out=staging.get(i).data();
                    if (scratch.length<out.remaining()) scratch=new byte[out.remaining()];
                    data.get(i).decode(out,scratch);
                }
            });
        }
        CompletableFuture.allOf(jobs).join();
    }

    GpuTextureView upload() {
        if (data.isEmpty()) return null;
        var device=RenderSystem.getDevice();
        var texture=device.createTexture("LabPBR planes",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA8_UNORM,width,height,1,level+1);
        try {
            var encoder=device.createCommandEncoder();
            var staging=new ArrayList<GpuBufferSlice.MappedView>(data.size());
            try {
                for (var band:data) {
                    long bytes=4L*(width>>band.mip())*band.rows();
                    staging.add(encoder.transientMemory().allocateStaging(bytes,4,GpuBuffer.USAGE_COPY_SRC));
                }
                decode(staging);
            } finally {
                staging.forEach(GpuBufferSlice.MappedView::close);
            }
            for (int i=0;i<data.size();i++) {
                var band=data.get(i);
                int w=width>>band.mip();
                encoder.copyBufferToTexture(staging.get(i).slice(),0,0,w,band.rows(),texture,0,band.y(),w,band.rows(),band.mip(),0);
            }
            return device.createTextureView(texture);
        } catch (Throwable t) {
            texture.close();
            throw t;
        }
    }
}
