package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.nio.ByteBuffer;
import static dev.kavora.shaders.terrain.ActorMotion.STRIDE;
import java.util.HashMap;

/** Consecutive-frame, camera-relative vertex correspondence. No references to native slices retained. */
final class MotionHistory {
    private static final int POSITION = DefaultVertexFormat.ENTITY.getElement(DefaultVertexFormat.POSITION_SEMANTIC_NAME).offset();
    private static final int UV = DefaultVertexFormat.ENTITY.getElement(DefaultVertexFormat.UV0_SEMANTIC_NAME).offset();
    private record Sample(float[] xyz, long uvHash) {}
    private HashMap<Object,Sample> old = new HashMap<>(), next = new HashMap<>();
    private float dx,dy,dz;

    void begin(boolean continuous, float eyeDeltaX, float eyeDeltaY, float eyeDeltaZ) {
        var swap = old;
        old = next;
        next = swap;
        next.clear();
        if (!continuous) old.clear();
        dx = eyeDeltaX;
        dy = eyeDeltaY;
        dz = eyeDeltaZ;
    }

    // Source is DefaultVertexFormat.ENTITY, output is a tightly packed RGBA16F second vertex stream.
    // Invalid ranges are zero-initialized by the caller. UV sequence detects most topology changes.
    boolean match(Object key, ByteBuffer vertices, int first, int count, ByteBuffer out, int base) {
        Sample prev = old.remove(key);
        boolean sameCount = prev != null && prev.xyz.length == count * 3;
        float[] xyz = sameCount ? prev.xyz : new float[count * 3];
        long uvHash = 0xcbf29ce484222325L;
        for (int i=0; i<count; i++) {
            int offset = (first+i)*STRIDE;
            uvHash = (uvHash ^ vertices.getLong(offset+UV))*0x100000001b3L;
        }
        boolean valid = sameCount && uvHash == prev.uvHash;
        int end = 0;
        for (int i=0; i<count; i++) {
            int v = (first+i)*STRIDE+POSITION;
            float x = vertices.getFloat(v), y = vertices.getFloat(v+4), z = vertices.getFloat(v+8);
            int at = i*3;
            if (valid) {
                float sx = xyz[at]-x-dx, sy = xyz[at+1]-y-dy, sz = xyz[at+2]-z-dz;
                valid = sx*sx+sy*sy+sz*sz < 15.99f;
                if (valid) {
                    int j=(base+i)*8;
                    out.putShort(j, Float.floatToFloat16(sx));
                    out.putShort(j+2, Float.floatToFloat16(sy));
                    out.putShort(j+4, Float.floatToFloat16(sz));
                    out.putShort(j+6, Float.floatToFloat16(1));
                    end++;
                }
            }
            xyz[at] = x;
            xyz[at+1] = y;
            xyz[at+2] = z;
        }
        if (!valid) for (int i=0;i<end;i++) out.putLong((base+i)*8,0);
        next.put(key,new Sample(xyz,uvHash));
        return valid;
    }
}
