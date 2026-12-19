package dev.voxel.world;

import dev.voxel.terrain.LabMipmaps;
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
    // Four native XYZ / UV vertices, atlas bounds, material and companion index.
    static final int STRIDE = (4*5+4+2)*Integer.BYTES;
    private static final Direction[] DIRECTIONS = Direction.values();
    private final DistantModels models;
    private final SurfaceWindow window;
    private ByteBuffer quads = direct(0);
    ByteBuffer instances = direct(SurfaceWindow.GROUP*SurfaceWindow.INSTANCE);
    private final IdentityHashMap<BlockState, Face[]> shapes = new IdentityHashMap<>();
    private final LinkedHashMap<String, Style> styles = new LinkedHashMap<>(256,.75f,true);
    private Style[] table = new Style[0];
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private int uploaded, templateBytes, nextStyle, nextCell;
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

    int templateBytes() { return templateBytes; }

    private void append(BakedQuad q, int meta) {
        if (quads.capacity()<templateBytes+STRIDE) {
            int size = Math.min(window.available(),Math.max(templateBytes+STRIDE,2*quads.capacity()));
            var next = direct(size);
            next.position(size-templateBytes).put(quads.slice(quads.capacity()-templateBytes,templateBytes));
            quads = next;
        }
        templateBytes += STRIDE;
        quads.position(quads.capacity()-templateBytes);
        for (int i=0; i<4; i++) {
            var p = q.position(i);
            long packed = q.packedUV(i);
            quads.putFloat(p.x()).putFloat(p.y()).putFloat(p.z());
            quads.putFloat(UVPair.unpackU(packed)).putFloat(UVPair.unpackV(packed));
        }
        var sprite = q.materialInfo().sprite();
        quads.putFloat(sprite.getU0()).putFloat(sprite.getV0()).putFloat(sprite.getU1()).putFloat(sprite.getV1());
        quads.putInt(meta | q.direction().get3DDataValue()<<19);
        quads.putInt(((LabMipmaps.Tag)sprite.contents()).voxel$materialIndex());
    }

    private Face[] bake(BlockState state) {
        var model = models.catalog.models.get(state);
        var parts = new ArrayList<BlockStateModelPart>();
        model.collectParts(RandomSource.create(0),parts);
        var list = new ArrayList<Face>();
        int slot = models.catalog.distantSlot(state);
        int kind = Math.min(8,TerrainClass.kind(state));
        int start = templateBytes;
        for (var part : parts) {
            for (int face=0; face<=6; ++face) {
                for (var q : part.getQuads(face==6 ? null : DIRECTIONS[face])) {
                    if (templateBytes+STRIDE>window.available()) {
                        templateBytes = start;
                        return null;
                    }
                    var m = q.materialInfo();
                    int address = (window.bytes-templateBytes-STRIDE)/4;
                    list.add(new Face(address,face==6 ? 0 : 1<<face,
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
        if (faces==null) return MISSING;
        int[] colors = new int[faces.length];
        for (int i=0; i<faces.length; i++) {
            int index = faces[i].tint;
            int c = index<0 ? 0xffffff : models.tint(material,index,0,0,0);
            colors[i] = Integer.reverseBytes(c)>>>8;
        }
        return new Style(material,faces,colors);
    }

    void begin() {
        nextStyle=0;
    }

    void startSection(int first) {
        nextCell=first;
        instances.clear();
    }

    /** Resolve the palette once, then publish complete 16³ sections independently. */
    boolean build(int cx, int cz, SurfaceRecord record, int end, long deadline) {
        if (table.length<record.names().length) table = new Style[record.names().length];
        while (nextStyle<record.names().length) {
            String name = record.names()[nextStyle];
            var style = styles.get(name);
            if (style == null) {
                styles.put(name,style=resolve(name));
            }
            table[nextStyle++] = style;
            if (System.nanoTime()>=deadline) return false;
        }
        while (nextCell<end) {
            int i = nextCell++;
            int cell = record.cells()[i], visible = cell>>>24;
            int x = cell&15, z = (cell>>4)&15, y = cell<<12>>20;
            if (x==0 && window.solid(cx-1,cz,16+z,y)) visible &= ~16;
            if (x==15 && window.solid(cx+1,cz,z,y)) visible &= ~32;
            if (z==0 && window.solid(cx,cz-1,48+x,y)) visible &= ~4;
            if (z==15 && window.solid(cx,cz+1,32+x,y)) visible &= ~8;
            var style = table[record.ids()[i]];
            if (style==MISSING) {
                instances.clear();
                return true;
            }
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
                if (instances.remaining()<SurfaceWindow.INSTANCE) {
                    int capacity = window.available()-templateBytes;
                    if (instances.position()+SurfaceWindow.INSTANCE>capacity) {
                        instances.clear();
                        return true;
                    }
                    instances = direct(Math.min(capacity,instances.capacity()*2)).put(instances.flip());
                }
                instances.putInt(block).putInt(face.index).putInt(style.colors[j]);
            }
            if ((i&127)==127 && System.nanoTime()>=deadline) return false;
        }
        return true;
    }

    void flush(BiConsumer<Integer,ByteBuffer> upload) {
        if (templateBytes>uploaded) {
            upload.accept(window.bytes-templateBytes,quads.slice(quads.capacity()-templateBytes,templateBytes-uploaded));
            uploaded = templateBytes;
        }
    }
}
