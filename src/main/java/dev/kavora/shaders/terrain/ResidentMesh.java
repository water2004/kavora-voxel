package dev.kavora.shaders.terrain;

import dev.kavora.shaders.world.SceneStream;
import dev.kavora.shaders.terrain.TerrainGeometry.Mesh;
import dev.kavora.shaders.terrain.TerrainGeometry.Section;

import java.util.ArrayList;
import java.util.HashMap;

import static dev.kavora.shaders.vk.TerrainLayout.*;

/** Optional read-only view of uploaded terrain, independent of camera culling.
 * A section owns any number of pages. Removing one moves at most one other page. */
public final class ResidentMesh {
    private static final int PAGE_BYTES = Integer.BYTES * PAGE_WORDS;
    public final SceneStream stream=new SceneStream();
    private static final class Page { int slot; }
    private final ArrayList<Page> slots=new ArrayList<>();
    private final HashMap<Section,ArrayList<Page>> owners=new HashMap<>();

    public int slots() { return slots.size()*PAGE_QUADS; }

    void reset() {
        owners.clear();
        slots.clear();
        stream.reset();
    }

    void replace(Section key,Mesh mesh) {
        var pages=owners.remove(key);
        if (pages!=null) for (var page:pages) {
            var last=slots.removeLast();
            int end=slots.size()*PAGE_BYTES;
            if (last!=page) {
                slots.set(page.slot,last);
                last.slot=page.slot;
                stream.rewrite(last.slot*PAGE_BYTES,PAGE_BYTES).put(stream.tail(end));
            }
            stream.truncate(end);
        }
        if (mesh==null || mesh.quads()==0) return;
        pages=new ArrayList<>();
        owners.put(key,pages);
        int first=0,layer=0;
        for (int count:new int[]{mesh.solid(),mesh.cutout(),mesh.translucent()}) {
            while (count>0) {
                int n=Math.min(count,PAGE_QUADS);
                var page=new Page();
                page.slot=slots.size();
                slots.add(page);
                pages.add(page);
                stream.append(PAGE_BYTES);
                var out=stream.rewrite(page.slot*PAGE_BYTES,PAGE_BYTES);
                out.putInt(key.x()).putInt(key.y()).putInt(key.z()).putInt(n|(layer<<16));
                out.asIntBuffer().put(mesh.vertices(),first*QUAD_WORDS,n*QUAD_WORDS);
                count-=n;
                first+=n;
            }
            layer++;
        }
    }
}
