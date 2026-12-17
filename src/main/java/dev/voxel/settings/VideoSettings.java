package dev.voxel.settings;

/** Renderer configuration is only published on Apply. Opening or previewing
 * a shader's controls has no access to this transaction. */
public final class VideoSettings {
    private static final ConfigFile<VideoOption> FILE = new ConfigFile<>("kavora-voxel.json",VideoOption.values());
    private static final VideoSettings INITIAL = new VideoSettings(FILE.load());
    private static volatile VideoSettings current = INITIAL;
    private final int[] values;

    private VideoSettings(int[] values) { this.values = values; }
    public static VideoSettings startup() { return INITIAL; }
    public static VideoSettings current() { return current; }
    public int get(VideoOption key) { return values[key.ordinal()]; }
    public boolean on(VideoOption key) { return get(key)!=0; }
    public float scale(VideoOption key) { return get(key)*.01f; }

    public VideoSettings with(VideoOption key, int value) {
        if (value == get(key)) return this;
        int[] next = values.clone();
        next[key.ordinal()] = Math.clamp(value,key.min,key.max);
        return new VideoSettings(next);
    }

    public boolean save() {
        if (this == current) return true;
        if (!FILE.save(values)) return false;
        current = this;
        return true;
    }
}
