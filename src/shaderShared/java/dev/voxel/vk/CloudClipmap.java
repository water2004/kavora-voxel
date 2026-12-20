package dev.voxel.vk;

import java.nio.ByteBuffer;

import static java.lang.Math.*;

/**
 * Four toroidal grids in the material frame of the wind. Tracking the last
 * submitted grid (rather than the last attempted render) matters on skipped
 * frames. Camera cuts do not invalidate geometry that is still in the ring.
 */
final class CloudClipmap {
    // Matches cloud_grid.glsl. Centres in texels, not metres. Eight-texel
    // alignment keeps complete bricks on either side of a scrolling window.
    private static final int[] PITCH = {14,36,96,224};
    // Test-only diagnostic views, selected before the warm-up of a scene.
    private static final boolean PROBES=Boolean.getBoolean("voxel.inspectClouds");
    private static final int SIDE = 256;
    private static final int ALIGN = 8;
    static final int VECTORS = 2*PITCH.length+2;
    private final int[] previous = new int[PITCH.length*2];
    private final int[] center = new int[previous.length];
    private int salt;
    private boolean valid, active;
    private double lastLight, direction;
    private double lastAltitude, altitude;

    void invalidate() { valid=false; }

    void reset(long biomeSeed) {
        invalidate();
        salt=(int)(biomeSeed^(biomeSeed>>>32));
    }

    private static int snap(double x,int pitch) {
        return (int)floor(x/(pitch*ALIGN)+.5)*ALIGN;
    }

    private static int shift(int value,int previous,boolean clear) {
        return clear ? SIDE : (int)clamp((long)value-previous,-SIDE,SIDE);
    }

    void write(Expressions v,ByteBuffer dst,boolean fresh,double x,double z,double time,
               double elapsed,double thunder,double humidityChange) {
        active=v.get("daylight")!=0 && v.get("clouds")!=0;
        // Only placement changes invalidate the static thermals. Color edits
        // and camera history resets still refresh weather and illumination.
        altitude=v.get("cumulus_altitude");
        boolean reset=!valid || altitude!=lastAltitude;
        boolean scroll=false;
        boolean jump=reset;
        for (int i=0;i<PITCH.length;i++) {
            int k=i*2;
            center[k]=snap(x,PITCH[i]);
            center[k+1]=snap(z,PITCH[i]);
            int dx=shift(center[k],previous[k],reset);
            int dz=shift(center[k+1],previous[k+1],reset);
            dst.putInt(center[k]).putInt(center[k+1]).putInt(dx).putInt(dz);
            scroll|=dx!=0 || dz!=0;
            jump|=abs(dx)>=32 || abs(dz)>=32;
        }
        for (int i=0;i<PITCH.length;i++) {
            // Keep the material-space residual small even at the world border.
            dst.putFloat((float)(x-(double)center[2*i]*PITCH[i]));
            dst.putFloat((float)(z-(double)center[2*i+1]*PITCH[i]));
            dst.putFloat(PITCH[i]).putFloat(1f/PITCH[i]);
        }
        direction=v.get("lightAngle");
        boolean relight=fresh || jump || abs(direction-lastLight)>.03 || abs(elapsed)>2
                || abs(humidityChange)>.06;
        v.set("cloudScroll",scroll);
        v.set("cloudRelight",relight);
        int mode=(int)v.get("cloud_rendering");
        if (PROBES) mode|=clamp(Integer.getInteger("voxel.cloudProbe",0),0,15)<<2;
        // A moving rain base can cross a vertical cell before the next
        // four-frame promotion. Tighten the cadence as that change grows.
        double rate=abs(humidityChange);
        int mask=rate>.0021 ? 0 : rate>.00055 ? 1 : 3;
        mode|=mask<<6;
        dst.putInt(salt).putInt(mode).putInt(relight?1:0).putFloat((float)thunder);
        // Slow synoptic flow and eddies move independently *relative* to
        // the volume. Unit cycles are wrapped before conversion to float.
        dst.putFloat((float)IEEEremainder(3.3*time/32768,1)).putFloat((float)IEEEremainder(-1.4*time/32768,1));
        dst.putFloat((float)IEEEremainder(-2.1*time/32768,1)).putFloat((float)IEEEremainder(2.8*time/32768,1));
    }

    void commit() {
        valid=active;
        lastLight=direction;
        lastAltitude=altitude;
        System.arraycopy(center,0,previous,0,center.length);
    }
}
