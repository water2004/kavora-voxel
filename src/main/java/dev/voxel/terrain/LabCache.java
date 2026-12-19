package dev.voxel.terrain;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32C;
import net.fabricmc.loader.api.FabricLoader;
import net.jpountz.lz4.LZ4Factory;
import net.minecraft.resources.Identifier;

/** One replaceable cache per atlas. Keep bands compressed between reload and
 * first use. The transfer size limits scratch space, never texture resolution. */
final class LabCache {
    private static final int MAGIC=0x4b564d02;
    private static final int TRANSFER_BYTES=2<<20;
    private static final LZ4Factory CODEC=LZ4Factory.fastestJavaInstance();
    private final Path path;
    private final byte[] key;
    private final int width,height,level;

    LabCache(Identifier atlas,byte[] key,int width,int height,int level) {
        this.path=FabricLoader.getInstance().getGameDir().resolve("kavora-voxel/materials")
                .resolve(atlas.getNamespace()+"-"+atlas.getPath().replace('/','_')+".lz4");
        this.key=key;
        this.width=width;
        this.height=height;
        this.level=level;
    }

    record Band(int mip,int y,int rows,byte[] bytes) {
        void decode(ByteBuffer out,byte[] scratch) {
            // LZ4 reads its own output. Staging memory can be write-combined,
            // so only issue a single forward copy to the mapped GPU buffer.
            int actual=CODEC.safeDecompressor().decompress(bytes,scratch);
            if (actual!=out.remaining()) throw new IllegalStateException("Invalid material band size");
            out.put(scratch,0,actual);
        }

        long checksum() {
            var crc=new CRC32C();
            crc.update(bytes);
            return crc.getValue();
        }
    }

    interface Writer {
        void fill(int mip,int start,int rows,byte[] bytes);
    }

    private int rows(int mip) {
        return Math.max(1,TRANSFER_BYTES/((width>>mip)*4));
    }

    List<Band> encode(Writer writer) {
        var bands=new ArrayList<Band>();
        for (int mip=0;mip<=level;mip++) {
            int h=height>>mip;
            for (int start=0;start<h;start+=rows(mip)) {
                int count=Math.min(rows(mip),h-start);
                var raw=new byte[count*(width>>mip)*4];
                writer.fill(mip,start,count,raw);
                bands.add(new Band(mip,start,count,CODEC.fastCompressor().compress(raw)));
            }
        }
        return bands;
    }

    List<Band> read() {
        if (!Files.isRegularFile(path)) return null;
        try (var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (in.readInt()!=MAGIC || in.readInt()!=width || in.readInt()!=height || in.readInt()!=level
                    || !Arrays.equals(in.readNBytes(key.length),key)) return null;
            var bands=new ArrayList<Band>();
            for (int mip=0;mip<=level;mip++) {
                int h=height>>mip;
                for (int start=0;start<h;start+=rows(mip)) {
                    int count=Math.min(rows(mip),h-start);
                    int size=in.readInt();
                    int raw=count*(width>>mip)*4;
                    if (size<=0 || size>CODEC.fastCompressor().maxCompressedLength(raw)) return null;
                    var band=new Band(mip,start,count,new byte[size]);
                    in.readFully(band.bytes);
                    if (band.checksum()!=in.readLong()) return null;
                    bands.add(band);
                }
            }
            return in.read()==-1 ? bands : null;
        } catch (IOException e) {
            return null;
        }
    }

    void save(List<Band> data) {
        try {
            Files.createDirectories(path.getParent());
            var temp=Files.createTempFile(path.getParent(),path.getFileName().toString(),".tmp");
            try {
                try (var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                    out.writeInt(MAGIC);
                    out.writeInt(width);
                    out.writeInt(height);
                    out.writeInt(level);
                    out.write(key);
                    for (var band:data) {
                        out.writeInt(band.bytes.length);
                        out.write(band.bytes);
                        out.writeLong(band.checksum());
                    }
                }
                Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            com.mojang.logging.LogUtils.getLogger().warn("Cannot cache LabPBR pixels at {}",path,e);
        }
    }
}
