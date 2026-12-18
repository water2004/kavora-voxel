package dev.voxel.frame;

import net.minecraft.client.renderer.GameRenderer;

/** Render-thread contract between Minecraft's render loop and world shading. */
public interface WorldRenderer extends AutoCloseable {
    /** Subpixel offsets, in render pixels. SDK reconstruction supplies its own sequence. */
    record Sample(float x,float y) {}
    java.util.List<Sample> jitter();
    HostSpec host();
    /** Pure preflight, also used during extraction before beginWorld. */
    boolean canRender(GameRenderer renderer);
    /** Inputs requested by the current graph, independent of camera visibility. */
    java.util.Set<dev.voxel.terrain.MeshCapture.Field> terrainFields();
    dev.voxel.terrain.TerrainGeometry terrainGeometry();
    Compilation preparePipelines();

    interface Compilation {
        record Progress(int finished, int total, String stage) {}
        Progress progress();
        double elapsedSeconds();
        boolean done();
        boolean failed();
    }

    /** Release scene overrides when rendering is disabled. */
    void beginFrame(boolean enabled);
    void beginWorld(GameRenderer renderer, PresentationFrame frame);
    void skipWorld();
    /** Record the world and run the original translucent draw exactly once. */
    boolean shade(GameRenderer renderer, PresentationFrame frame, Runnable translucent);
    void endFrame();
    @Override void close();

    /** Optional GPU timestamp boundaries, including foreground compositing. */
    enum Boundary { BEFORE_INTERPOLATION, AFTER_INTERPOLATION, BEFORE_PRESENT, AFTER_PRESENT }
    void mark(Boundary boundary);
}
