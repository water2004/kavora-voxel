package dev.kavora.shaders.vk;

/** Shared by section capture, resident uploads and the shader compiler.
 * Word counts are in uint32s. Both views use the same compact quad payload. */
public final class TerrainLayout {
    private TerrainLayout() {}

    public static final int VERTEX_WORDS = 5;
    public static final int QUAD_WORDS = 4 * VERTEX_WORDS;
    public static final int CHANGE_WORDS = 8;
    public static final int PAGE_QUADS = 64;
    public static final int PAGE_HEADER_WORDS = 4;
    public static final int PAGE_WORDS = PAGE_HEADER_WORDS + PAGE_QUADS * QUAD_WORDS;
}
