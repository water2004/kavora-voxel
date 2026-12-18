package dev.kavora.shaders.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Author-side conversion to layer-major, mip-major raw images. */
final class CloudFields {
    static void generate(Path source, Path target) throws IOException {
        var dir=source.resolve("sky/clouds");
        var planes=Files.readAllBytes(dir.resolve("revelation_maps.bin"));
        var fbm=Files.readAllBytes(dir.resolve("revelation_body.bin"));
        var vector=Files.readAllBytes(dir.resolve("revelation_curl.bin"));
        var maps=ByteBuffer.allocate(3*bytes(1024,1,6));
        var body=ByteBuffer.allocate(bytes(128,128,8));
        var curl=ByteBuffer.allocate(bytes(64,64,7));
        var data=ByteBuffer.allocate(4*fbm.length).order(ByteOrder.LITTLE_ENDIAN);
        // Layer 0 combines the weather and a repeating 512-square curl
        // tile. Layer 1 is ice detail. Auxiliary lookups in layer 2
        // occupy independent mip levels at their native resolutions.
        int weather = 4*1024*1024;
        int gradient = weather+4*256*256;
        int high = gradient+4*32*32;
        int twist = high+4*512*512;
        int ice = twist+4*512*512;
        data.put(planes,0,weather);
        for (int y=0;y<1024;y++) for (int x=0;x<1024;x++) {
            int src = twist+4*((y&511)*512+(x&511));
            data.put(4*(y*1024+x)+2,planes[src]).put(4*(y*1024+x)+3,planes[src+1]);
        }
        levels(maps,data.flip(),0,0,6,1024,1);
        levels(maps,data.clear().put(planes,ice,weather).flip(),1,0,6,1024,1);
        levels(maps,data.clear().put(planes,high,twist-high).flip(),2,1,1,512,1);
        levels(maps,data.clear().put(planes,weather,gradient-weather).flip(),2,2,1,256,1);
        levels(maps,data.clear().put(planes,gradient,high-gradient).flip(),2,5,1,32,1);

        // Store E[n] and E[n²] *before* filtering. Mips of n alone
        // erase fractional coverage at the condensation threshold.
        data.clear();
        for (byte sample : fbm) {
            int n = sample & 255;
            data.putShort((short)(n*257)).putShort((short)((n*n*257+127)/255));
        }
        levels(body,data.flip(),0,0,8,128,128);
        levels(curl,data.clear().put(vector).flip(),0,0,7,64,64);

        Files.write(target.resolve("maps.rgba8"),maps.array());
        Files.write(target.resolve("body.rg16"),body.array());
        Files.write(target.resolve("curl.rgba8"),curl.array());
    }

    private static int bytes(int size,int depth,int count) {
        int bytes=0;
        for(int i=0;i<count;i++,size/=2,depth=Math.max(1,depth/2)) bytes+=4*size*size*depth;
        return bytes;
    }
    private static void levels(ByteBuffer dst,ByteBuffer data,int layer,int first,int count,int size,int depth) {
        boolean wide = depth == 128;
        if (layer==2) dst.position(2*bytes(1024,1,6)+bytes(1024,1,first));
        for (int i=0;i<count;i++) {
            dst.put(data.duplicate());
            if (i+1==count) break;
            halve(data,size,depth,wide);
            size/=2;
            depth=Math.max(1,depth/2);
            data.limit(4*size*size*depth);
        }
    }

    private static void halve(ByteBuffer data, int side, int depth, boolean wide) {
        int taps = depth==1 ? 4 : 8;
        int width = wide ? 2 : 1;
        int dst = 0;
        for (int z=0;z<depth;z+=2) for (int y=0;y<side;y+=2) for (int x=0;x<side;x+=2) {
            int base = 4*((z*side+y)*side+x);
            for (int c=0;c<4;c+=width) {
                int sum = taps/2;
                for (int i=0;i<taps;i++) {
                    int p = base+c+4*((i&1)+side*((i>>1&1)+side*(i>>2)));
                    sum += wide ? data.getShort(p)&65535 : data.get(p)&255;
                }
                if (wide) data.putShort(dst+c,(short)(sum/taps));
                else data.put(dst+c,(byte)(sum/taps));
            }
            dst += 4;
        }
    }

}
