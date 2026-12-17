package dev.voxel.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.voxel.settings.Option;
import dev.voxel.settings.Settings;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import static net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses.*;

/** Render-thread handoff. Retain packed positions and optical attributes only until the next build. */
public final class RayMeshes {
    record Section(int x, int y, int z) {}
    record Mesh(int[] positions, int[] optics, int solid, int count) {
        int vertexBytes() { return count * 6 * 12; }
        int opticalBytes() { return (count - solid) * 5 * 4; }

        // Sodium's compact U20x3 encoding, relative to the owning section.
        void vertices(ByteBuffer dst) {
            for (int q=0; q<count; q++) for (int index : TRIANGLES) {
                int i = q * 8 + 2 * index;
                int hi = positions[i], lo = positions[i+1];
                for (int shift=0; shift<30; shift+=10) {
                    int component = ((hi >>> shift & 1023) << 10) | (lo >>> shift & 1023);
                    dst.putFloat(component * (32f / CompactChunkVertex.POSITION_MAX_VALUE) - 8f);
                }
            }
        }
    }

    private static final int[] TRIANGLES = {0,1,2,2,3,0};
    private static final int STRIDE = CompactChunkVertex.STRIDE;
    static final LinkedHashMap<Section, Mesh> pending = new LinkedHashMap<>();
    static long generation;

    private RayMeshes() {}

    private static boolean capturing;

    public static boolean enabled() { return capturing && DeviceProfile.raysAvailable(); }

    public static void capture(boolean active) {
        capturing = active;
        reset();
    }

    public static boolean requested() {
        return DeviceProfile.raysAvailable() && Settings.saved().on(Option.ENABLED) && Settings.saved().on(Option.SHADOW_MODE);
    }

    public static void reset() {
        pending.clear();
        generation++;
    }

    public static void remove(int x, int y, int z) {
        if (enabled()) pending.put(new Section(x,y,z), null);
    }

    private static int quads(ChunkBuildOutput output, TerrainRenderPass pass) {
        var mesh = output.getMesh(pass);
        return mesh == null ? 0 : mesh.getVertexData().getLength() / (4 * STRIDE);
    }

    public static void upload(ChunkBuildOutput output) {
        if (!(ChunkMeshFormats.getCurrent() instanceof CompactChunkVertex)) {
            DeviceProfile.of(RenderSystem.getDevice()).disableRays(new IllegalStateException("Unsupported Sodium vertex format"));
            return;
        }
        var section = output.section;
        var key = new Section(section.getChunkX(), section.getChunkY(), section.getChunkZ());
        int solid = quads(output, SOLID);
        int optical = quads(output, CUTOUT) + quads(output, TRANSLUCENT);
        int[] positions = new int[8 * (solid + optical)];
        int[] optics = new int[5 * optical];
        int count = 0;
        for (var pass : ALL) {
            var mesh = output.getMesh(pass);
            if (mesh == null) continue;
            ByteBuffer src = mesh.getVertexData().getDirectBuffer();
            for (int p=0; p<src.remaining(); p+=4*STRIDE) {
                int material = src.getInt(p+16) >>> 19 & 31;
                // Water has a separate refracted path. Keep transmitting glass
                // and ice, without admitting water or translucent effects.
                if (pass == TRANSLUCENT && (material < 4 || material > 6)) continue;
                int base = (count-solid) * 5;
                for (int i=0; i<4; i++) {
                    int at = p+i*STRIDE;
                    positions[count*8+i*2] = src.getInt(at);
                    positions[count*8+i*2+1] = src.getInt(at+4);
                    if (pass != SOLID) optics[base+i] = src.getInt(at+12);
                }
                if (pass != SOLID) optics[base+4] = material;
                count++;
            }
        }
        pending.put(key, count == 0 ? null : new Mesh(positions,optics,solid,count));
    }
}
