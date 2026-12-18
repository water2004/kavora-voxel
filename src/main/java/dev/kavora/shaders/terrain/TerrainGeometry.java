package dev.kavora.shaders.terrain;

import dev.kavora.shaders.world.SceneStream;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex;

import java.util.LinkedHashMap;
import java.util.Map;

import static dev.kavora.shaders.vk.TerrainLayout.*;
import static net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses.*;

/** One accepted section replacement per coordinate per submitted frame.
 * Capture is independent of the GPU backend and any visibility policy. */
public final class TerrainGeometry {
    public record Section(int x,int y,int z) {}
    public record Mesh(int solid,int cutout,int translucent,int[] vertices) {
        public int quads() { return solid+cutout+translucent; }
    }

    private static final int QUAD_BYTES=Integer.BYTES*QUAD_WORDS;
    private static final TerrainRenderPass[] LAYERS={SOLID,CUTOUT,TRANSLUCENT};
    private final LinkedHashMap<Section,Mesh> pending=new LinkedHashMap<>();
    public final SceneStream changes;
    private int quads, generation;
    private boolean refresh;

    public final ResidentMesh resident;

    public TerrainGeometry(boolean exportChanges,boolean exportMesh) {
        resident=exportMesh?new ResidentMesh():null;
        changes=exportChanges ? new SceneStream() : null;
    }

    public int generation() { return generation; }
    public int count() { return pending.size(); }
    public int quads() { return quads; }
    public Map<Section,Mesh> pending() { return pending; }
    public void requestRefresh() { refresh=true; }
    boolean refreshing() { return refresh; }

    void reset() {
        generation++;
        if (resident!=null) resident.reset();
        refresh=false;
        publish();
    }

    private void replace(Section key,Mesh mesh) {
        Mesh old=pending.put(key,mesh);
        if (old!=null) quads-=old.quads();
        if (mesh!=null) quads=Math.addExact(quads,mesh.quads());
    }

    void remove(int x,int y,int z) { replace(new Section(x,y,z),null); }

    private static int quads(ChunkBuildOutput output,TerrainRenderPass pass,int stride) {
        var mesh=output.getMesh(pass);
        return mesh==null ? 0 : mesh.getVertexData().getLength()/(4*stride);
    }

    void upload(ChunkBuildOutput output) {
        var s=output.section;
        var key=new Section(s.getChunkX(),s.getChunkY(),s.getChunkZ());
        var format=ChunkMeshFormats.getCurrent();
        if (!(format instanceof CompactChunkVertex || format instanceof QuadVertex)
                || CompactChunkVertex.STRIDE != Integer.BYTES * VERTEX_WORDS) {
            // Withdraw stale geometry rather than interpreting an unknown layout.
            replace(key,null);
            return;
        }
        int stride=format.getVertexFormat().getVertexSize();
        int solid=quads(output,SOLID,stride),cutout=quads(output,CUTOUT,stride),translucent=quads(output,TRANSLUCENT,stride);
        int count=Math.addExact(solid,Math.addExact(cutout,translucent));
        int[] vertices=new int[Math.multiplyExact(count,QUAD_WORDS)];
        int at=0;
        for (var pass:LAYERS) {
            var mesh=output.getMesh(pass);
            if (mesh==null) continue;
            var src=mesh.getVertexData().getDirectBuffer().asIntBuffer();
            // The graph exports compact vertices regardless of optional raster attributes.
            if (stride==CompactChunkVertex.STRIDE) {
                int n=src.remaining();
                src.get(vertices,at,n);
                at+=n;
            } else {
                for (int offset=0;offset<src.limit();offset+=stride/Integer.BYTES) {
                    src.get(offset,vertices,at,VERTEX_WORDS);
                    at+=VERTEX_WORDS;
                }
            }
        }
        replace(key,new Mesh(solid,cutout,translucent,vertices));
    }

    /** The section list and its vertex payload form a single atomic delta.
     * Consumers own any resident copy. An empty mesh differs from eviction. */
    public void prepare() {
        if (resident!=null) pending.forEach(resident::replace);
        if (changes==null) return;
        changes.reset();
        // Reserve the complete delta first. Growing an append-only stream
        // invalidates all previously acquired CPU slices.
        int header=Math.addExact(16,Math.multiplyExact(count(),Integer.BYTES * CHANGE_WORDS));
        int bytes=Math.multiplyExact(quads,QUAD_BYTES);
        var table=changes.append(Math.addExact(header,bytes));
        table.putInt(count()).putInt(quads).putInt(generation).putInt(0);
        var data=table.slice(header,bytes).order(table.order()).asIntBuffer();
        int first=0;
        for (var entry:pending.entrySet()) {
            var key=entry.getKey();
            var mesh=entry.getValue();
            table.putInt(key.x).putInt(key.y).putInt(key.z).putInt(first);
            if (mesh==null) {
                table.putLong(0).putLong(0);
                continue;
            }
            table.putInt(mesh.solid).putInt(mesh.cutout).putInt(mesh.translucent).putInt(1);
            data.put(mesh.vertices);
            first+=mesh.quads();
        }
    }

    public void publish() {
        pending.clear();
        quads=0;
    }
}
