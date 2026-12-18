package dev.voxel.shader.spi;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;

/**
 * Internal boundary between a pack runtime and Minecraft. The shader-facing
 * interface lives in GLSL. Pack authors do not implement this Java interface.
 * Calls are on the render thread. Compilation may continue on a worker.
 */
public interface PackAdapter extends AutoCloseable {
    enum Exports {
        /** A finished scene, without frame generation inputs. */
        COLOR,
        /** Also exports unjittered motion and depth for frame interpolation. */
        MOTION_DEPTH,
        /** Also supplies a pre-tonemap HDR boundary and a reactive mask. */
        TEMPORAL_HDR;

        public boolean interpolation() { return this != COLOR; }
        public boolean reconstruction() { return this == TEMPORAL_HDR; }
    }

    /** Subpixel offsets, in render pixels. SDK reconstruction supplies its own sequence. */
    record Sample(float x,float y) {}
    default java.util.List<Sample> jitter() { return java.util.List.of(); }

    default boolean installed() { return true; }
    default Exports exports() { return Exports.COLOR; }
    HostSpec host();
    /** Pure preflight, also used during extraction before beginWorld. */
    boolean canRender(GameRenderer renderer);
    /** Inputs requested by the current graph, independent of camera visibility. */
    default java.util.Set<dev.voxel.terrain.MeshCapture.Field> terrainFields() { return java.util.Set.of(); }
    default dev.voxel.terrain.TerrainGeometry terrainGeometry() { return null; }
    void openOptions(Screen parent);
    default net.minecraft.network.chat.Component stage(String name) {
        return net.minecraft.network.chat.Component.translatableWithFallback("kv.stage."+name,name);
    }
    default Compilation preparePipelines() { return null; }

    interface Compilation {
        record Progress(int finished, int total, String stage) {}
        Progress progress();
        double elapsedSeconds();
        boolean done();
        boolean failed();
    }

    /** Called even when disabled so the adapter can release scene overrides. */
    default void beginFrame(boolean enabled) {}
    void beginWorld(GameRenderer renderer, ShaderFrame frame);
    void skipWorld();
    /** A pack may insert a graph prefix before the last terrain draw. The
     * draw remains inside Minecraft's original call chain and runs once. */
    boolean shade(GameRenderer renderer, ShaderFrame frame, Runnable translucent);
    default void endFrame() {}
    @Override void close();

    /** Optional GPU timestamp boundaries, including foreground compositing. */
    enum Boundary { BEFORE_INTERPOLATION, AFTER_INTERPOLATION, BEFORE_PRESENT, AFTER_PRESENT }
    default void mark(Boundary boundary) {}
}
