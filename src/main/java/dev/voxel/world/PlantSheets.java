package dev.voxel.world;

import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.ByteBuffer;

/** Compact double-sided vertical cutouts. Only used by cells with no outline boxes. */
final class PlantSheets {
    private static final float EPS = .0001f;
    private final int[] ends = new int[4], vertical = new int[4];
    private final long[] corners = new long[4];
    private final int offsets;
    private int count;

    PlantSheets(BlockState state) {
        // Both standard position offsets reach their negative limits at
        // (0,0,0). The shader derives the offsets from the world XZ seed.
        var atOrigin = state.getOffset(BlockPos.ZERO);
        offsets = quantize(-atOrigin.x, 240) << 16 | Math.min(127, quantize(-atOrigin.y, 240)) << 24;
    }

    void add(BakedQuad quad) {
        if (count >= 4) return;
        // Find the bottom edge, preserving winding. Its opposite edge
        // must be a straight vertical translation with the same U range.
        for (int i = 0; i < 4; i++) {
            var a = quad.position(i);
            var b = quad.position((i+1)&3);
            var c = quad.position((i+2)&3);
            var d = quad.position((i+3)&3);
            if (Math.abs(a.y()-b.y()) > EPS || c.y()-a.y() < EPS || Math.abs(c.y()-d.y()) > EPS) continue;
            if (Math.abs(a.x()-d.x())+Math.abs(a.z()-d.z())+Math.abs(b.x()-c.x())+Math.abs(b.z()-c.z()) > EPS) continue;
            if (!inBounds(a.x()) || !inBounds(b.x()) || !inBounds(a.z()) || !inBounds(b.z())
                    || !inBounds(a.y()) || !inBounds(c.y())) continue;
            long ua = quad.packedUV(i), ub = quad.packedUV((i+1)&3), uc = quad.packedUV((i+2)&3);
            if (UVPair.unpackV(ua)!=UVPair.unpackV(ub) || UVPair.unpackU(ub)!=UVPair.unpackU(uc)) continue;
            int lo = packPoint(a.x(),a.z()), hi = packPoint(b.x(),b.z());
            if (lo==hi) return;
            int edge = lo | hi << 16;
            int info = quantize(a.y(),240) | quantize(c.y(),240) << 8 | offsets;
            if (quad.materialInfo().isTinted()) info |= 1 << 31;
            for (int k = 0; k < count; k++) {
                if (ends[k]==edge || ends[k]==Integer.rotateLeft(edge,16)) return;
            }
            ends[count] = edge;
            vertical[count] = info;
            corners[count] = Integer.toUnsignedLong(uv(ua)) | (long)uv(uc) << 32;
            count++;
            return;
        }
    }

    // Four atlas rectangles and eight spare box words occupy the same
    // 96-byte record as a cube, pane or stair. No per-instance data.
    int write(ByteBuffer data, int start) {
        for (int i = 0; i < count; i++) {
            data.putLong(start + 16 + i * 8, corners[i]);
            data.putInt(start + 64 + i * 8, ends[i]);
            data.putInt(start + 68 + i * 8, vertical[i]);
        }
        return count;
    }

    private static boolean inBounds(float x) {
        return x >= -EPS && x <= 1+EPS;
    }

    private static int quantize(double x, int scale) {
        return (int)Math.round(Math.clamp(x, 0., 1.) * scale);
    }

    private static int packPoint(float x, float z) {
        // A 240-step grid represents sixteenths and the common 5% inset exactly.
        return quantize(x,240) | quantize(z,240) << 8;
    }

    private static int uv(long packed) {
        // Same atlas grid as Sodium's compact vertex format, before edge bias.
        return quantize(UVPair.unpackU(packed),32768) | quantize(UVPair.unpackV(packed),32768) << 16;
    }
}
