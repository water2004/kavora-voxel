package dev.voxel.vk;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/** Expand authored textures into the layer-major, mip-major Vulkan layout. */
final class CloudFields {
    static void generate(Path source, Path target) throws IOException {
        Path dir=source.resolve("sky/clouds");
        // Cirrus and erosion include their complete mip chains.
        Files.write(target.resolve("cirrus.rgba8"),read(dir,"cirrus",11_184_808));
        Files.write(target.resolve("billows.rgba8"),read(dir,"erosion",9_586_980));
        // All 96 x 64 x 96 cells have aligned boundaries through level 3.
        int w=384,h=256,d=192;
        byte[] atlas=read(dir,"thermals",w*h*d*4);
        try (OutputStream out=Files.newOutputStream(target.resolve("thermals.rgba8"))) {
            for (int i=0;i<4;i++) {
                out.write(atlas,0,w*h*d*4);
                if (i==3) break;
                halve(atlas,w,h,d);
                w/=2;
                h/=2;
                d/=2;
            }
        }
    }

    private static byte[] read(Path dir,String name,int size) throws IOException {
        try (var stream=new GZIPInputStream(Files.newInputStream(dir.resolve(name+".gz")))) {
            byte[] data=stream.readNBytes(size);
            if (data.length!=size || stream.read()!=-1) throw new IOException("Invalid texture length for "+name);
            return data;
        }
    }

    // Average premultiplied samples using an integer box filter. In-place
    // reduction is safe because the write cursor never overtakes the reads.
    private static void halve(byte[] data,int w,int h,int depth) {
        int dst=0, row=w*4, slice=h*row;
        for (int z=0;z<depth;z+=2) for (int y=0;y<h;y+=2) for (int x=0;x<w;x+=2) {
            int base=z*slice+y*row+x*4;
            for (int c=0;c<4;c++) {
                int sum=4;
                for (int i=0;i<8;i++) {
                    int p=base+c+4*(i&1)+row*((i>>1)&1)+slice*(i>>2);
                    sum+=data[p]&255;
                }
                data[dst++]=(byte)(sum/8);
            }
        }
    }
}
