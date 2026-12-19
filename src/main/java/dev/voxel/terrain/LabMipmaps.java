package dev.voxel.terrain;

import dev.voxel.settings.VideoSettings;
import dev.voxel.settings.VideoOption;
import com.mojang.blaze3d.platform.NativeImage;
import java.util.Arrays;

/** Mip zero and all animation frames stay in the original stitched sprite.
 *  These channels store linear data, including at zero alpha. */
public enum LabMipmaps {
    NORMAL, SPECULAR;

    public static final boolean ENABLED = VideoSettings.startup().on(VideoOption.LAB_PBR);

    public interface Tag {
        void voxel$material(LabMipmaps role);
        Relief voxel$relief();
        void voxel$materialIndex(int id);
        int voxel$materialIndex();
    }

    /** Exact height grid shared by all frames of a sprite. Normal, AO and
     *  colour detail do not need to have the same frequency as height. */
    public record Relief(int columns, int rows, int top, int bottom) {
        public static Relief measure(NativeImage image, int width, int height) {
            int sx=width, sy=height, low=255, high=0;
            for (int y=0; y<image.getHeight(); y++) {
                int left=0;
                for (int x=0; x<image.getWidth(); x++) {
                    int a=image.getPixel(x,y)>>>24;
                    low=Math.min(low,a);
                    high=Math.max(high,a);
                    // Every discontinuity must land on a cell boundary.
                    // Frame boundaries are multiples of the initial strides.
                    if (sx>1 && x%sx!=0 && a!=left) sx=gcd(sx,x);
                    if (sy>1 && y%sy!=0 && a!=(image.getPixel(x,y-1)>>>24)) sy=gcd(sy,y);
                    left=a;
                }
            }
            return new Relief(width/sx,height/sy,255-high,255-low);
        }

        private static int gcd(int a, int b) {
            while (b!=0) {
                int r=a%b;
                a=b;
                b=r;
            }
            return a;
        }
    }

    public NativeImage[] extend(NativeImage[] old, int level) {
        if (old.length>level) return old;
        var levels = Arrays.copyOf(old,level+1);
        try {
            for (int i=old.length; i<=level; ++i) {
                var src = levels[i-1];
                int w = Math.max(1,src.getWidth()/2), h = Math.max(1,src.getHeight()/2);
                var dst = levels[i] = new NativeImage(w,h,false);
                for (int y=0; y<h; y++) {
                    int v = Math.min(y*2+1,src.getHeight()-1);
                    for (int x=0; x<w; x++) {
                        int u = Math.min(x*2+1,src.getWidth()-1);
                        dst.setPixel(x,y,reduce(src.getPixel(x*2,y*2),src.getPixel(u,y*2),
                                src.getPixel(x*2,v),src.getPixel(u,v)));
                    }
                }
            }
            return levels;
        } catch (Throwable t) {
            for (int i=old.length; i<=level; ++i) if (levels[i]!=null) levels[i].close();
            throw t;
        }
    }

    private static int sq(int p) { int r=255-((p>>16)&255); return r*r; }

    int reduce(int a, int b, int c, int d) {
        if (a==b && c==d && a==c) return a;
        int alpha=0, rough=0, f0=0, metals=0, metal=0, porous=0, scatter=0, pores=0;
        for (int i=0; i<4; ++i) {
            int p=switch (i) { case 0 -> a; case 1 -> b; case 2 -> c; default -> d; };
            int g=p>>8&255, blue=p&255, e=p>>>24;
            if (this==NORMAL) {
                alpha+=e;
                rough+=p>>16&255;
                f0+=g;
                porous+=blue;
            } else {
                if (e!=255) alpha+=e;
                rough+=sq(p);
                if (g<230) f0+=g;
                else {
                    if (metals==0 || g==(a>>8&255) || (i>1 && g==(b>>8&255)) || (i>2 && g==(c>>8&255))) metal=g;
                    metals++;
                }
                if (blue<=64) { porous+=blue; pores++; }
                else scatter+=blue;
            }
        }
        if (this==NORMAL) return (alpha+2)/4<<24 | (rough+2)/4<<16 | (f0+2)/4<<8 | (porous+2)/4;
        // Never interpolate metal indices into dielectrics, porosity into
        // transmission, or the RGB sentinel into an emissive edge.
        int r=255-(int)Math.round(Math.sqrt(rough*.25));
        int g=metals>=2 ? metal : Math.round((float)f0/(4-metals));
        int blue=pores>=2 ? Math.round((float)porous/pores) : Math.round((float)scatter/(4-pores));
        int e=(a&b&c&d)>>>24==255 ? 255 : (alpha+2)/4;
        return e<<24 | r<<16 | g<<8 | blue;
    }
}
