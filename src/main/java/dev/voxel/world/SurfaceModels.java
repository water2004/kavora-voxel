package dev.voxel.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.function.BiConsumer;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

/** A quad template is shared by all instances, including across biome and region boundaries. */
final class SurfaceModels {
    static final int STRIDE = 48, CAPACITY = 65536, BYTES = CAPACITY * STRIDE;
    static final int MAX_FACES = 32768;
    private static final Direction[] DIRECTIONS = Direction.values();
    private final DistantModels models;
    private final SurfaceWindow window;
    private final ByteBuffer quads = direct(BYTES);
    final ByteBuffer instances = direct(8*MAX_FACES);
    private final IdentityHashMap<BlockState, Face[]> shapes = new IdentityHashMap<>();
    private final LinkedHashMap<String, Style> styles = new LinkedHashMap<>(256,.75f,true);
    private final Style[] table = new Style[1024];
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private int uploaded, nextStyle, nextCell;
    private record Face(int index, int cull, int tint) {}
    private record Style(DistantModels.Material material, Face[] faces, int[] colors) {}
    private static final Style MISSING = new Style(null,new Face[0],new int[0]);

    SurfaceModels(DistantModels models, SurfaceWindow window) {
        this.models = models;
        this.window = window;
    }

    static ByteBuffer direct(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private static int coordinate(float v) {
        return Math.clamp(Math.round(v*256)+256,0,1023);
    }

    private static int uv(float u, float v) {
        return Math.round(u*65535) | Math.round(v*65535)<<16;
    }

    private void append(BakedQuad q, int meta) {
        for (int i=0; i<4; i++) {
            var p = q.position(i);
            quads.putInt(coordinate(p.x()) | coordinate(p.y())<<10 | coordinate(p.z())<<20);
        }
        for (int i=0; i<4; i++) {
            long packed = q.packedUV(i);
            quads.putInt(uv(UVPair.unpackU(packed),UVPair.unpackV(packed)));
        }
        var sprite = q.materialInfo().sprite();
        quads.putInt(uv(sprite.getU0(),sprite.getV0())).putInt(uv(sprite.getU1(),sprite.getV1()))
                .putInt(meta | q.direction().get3DDataValue()<<19).putInt(0);
    }

    private Face[] bake(BlockState state) {
        var model = models.optics.palette.models.get(state);
        var parts = new ArrayList<BlockStateModelPart>();
        model.collectParts(RandomSource.create(0),parts);
        var list = new ArrayList<Face>();
        int slot = models.optics.distantSlot(state);
        int kind = Math.min(8,BlockOptics.describe(state)>>>24);
        int start = quads.position();
        for (var part : parts) {
            for (int face=0; face<=6; ++face) {
                for (var q : part.getQuads(face==6 ? null : DIRECTIONS[face])) {
                    if (quads.remaining()<STRIDE || list.size()>=512) {
                        quads.position(start);
                        return new Face[0];
                    }
                    var m = q.materialInfo();
                    list.add(new Face(quads.position()/STRIDE,face==6 ? 0 : 1<<face,
                            m.isTinted() ? m.tintIndex() : -1));
                    append(q,slot | kind<<15);
                }
            }
        }
        return list.toArray(Face[]::new);
    }

    private Style resolve(String name) {
        var material = models.parse(name);
        if (material == null) return MISSING;
        var faces = shapes.computeIfAbsent(material.state(),this::bake);
        int[] colors = new int[faces.length];
        for (int i=0; i<faces.length; i++) {
            int index = faces[i].tint;
            int c = index<0 ? 0xffffff : models.tint(material,index,0,0,0);
            colors[i] = (c>>8 & 0xf800) | (c>>5 & 0x7e0) | (c>>3 & 31);
        }
        return new Style(material,faces,colors);
    }

    void reset() {
        nextCell = nextStyle = 0;
        instances.clear();
    }

    /** Resume on a palette or block boundary, publishing the whole chunk atomically. */
    boolean build(int cx, int cz, SurfaceRecord record, long deadline) {
        while (nextStyle<record.names().length) {
            String name = record.names()[nextStyle];
            var style = styles.get(name);
            if (style == null) {
                if (styles.size()>=8192) styles.pollFirstEntry();
                styles.put(name,style=resolve(name));
            }
            if (style == MISSING) {
                instances.clear();
                return true;
            }
            table[nextStyle++] = style;
            if (System.nanoTime()>=deadline) return false;
        }
        while (nextCell<record.cells().length) {
            int i = nextCell++;
            int cell = record.cells()[i], visible = cell>>>24;
            int x = cell&15, z = (cell>>4)&15, y = cell<<12>>20;
            if (x==0 && window.solid(cx-1,cz,16+z,y)) visible &= ~16;
            if (x==15 && window.solid(cx+1,cz,z,y)) visible &= ~32;
            if (z==0 && window.solid(cx,cz-1,48+x,y)) visible &= ~4;
            if (z==15 && window.solid(cx,cz+1,32+x,y)) visible &= ~8;
            var style = table[record.ids()[i]];
            var state = style.material.state();
            if (visible==0 && state.isSolidRender()) continue;
            int offset = 0x88;
            if (state.hasOffsetFunction()) {
                var v = state.getOffset(pos.set(cx*16+x,y,cz*16+z));
                offset = Math.clamp(8+Math.round(v.x*24),0,15) | Math.clamp(8+Math.round(v.z*24),0,15)<<4;
            }
            int block = (cell&0xffffff) | offset<<24;
            for (int j=0; j<style.faces.length; ++j) {
                Face face = style.faces[j];
                if (face.cull!=0 && (visible & face.cull)==0) continue;
                if (!instances.hasRemaining()) {
                    instances.clear(); // A partial mesh must never displace the complete column fallback.
                    return true;
                }
                instances.putInt(block).putInt(face.index | style.colors[j]<<16);
            }
            if ((i&127)==127 && System.nanoTime()>=deadline) return false;
        }
        return true;
    }

    void flush(BiConsumer<Integer,ByteBuffer> upload) {
        int end = quads.position();
        if (end>uploaded) {
            upload.accept(SurfaceWindow.QUADS+uploaded,quads.slice(uploaded,end-uploaded));
            uploaded = end;
        }
    }
}
