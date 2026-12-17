package dev.voxel.world;

import dev.voxel.vk.PackSpec;
import dev.voxel.vk.PackSpec.Input;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.function.BiConsumer;

/** Independent descriptor ranges in one allocation, chosen by the pack.
 * Producers see offsets relative to their own binding only. */
public final class WorldInputs {
    public record Range(int offset,int bytes) {}
    private final EnumMap<Input,Range> ranges = new EnumMap<>(Input.class);
    private int bytes;
    final PackSpec.BlockRule[] rules;
    public final boolean captureCells;
    public final boolean active;

    public WorldInputs(PackSpec spec) {
        rules = spec.rules;
        add(spec,Input.voxels,VoxelWorld.STREAM_BYTES);
        add(spec,Input.blockModels,OpticalPalette.BYTES);
        add(spec,Input.voxelIndex,VoxelBricks.BYTES);
        add(spec,Input.precipitation,RainColumns.BYTES);
        add(spec,Input.areaSources,LavaSurfaces.BYTES);
        add(spec,Input.emitterBricks,LightBricks.BYTES);
        captureCells = has(Input.voxels) || has(Input.voxelIndex) || has(Input.areaSources);
        active = bytes!=0 || spec.distant() || spec.reads(Input.lights);
    }

    private void add(PackSpec spec,Input input,int length) {
        if (!spec.reads(input)) return;
        ranges.put(input,new Range(bytes,length));
        bytes += length;
    }

    // A lights-only pack still needs a valid descriptor with no visible emitters.
    public int bytes() { return active ? Math.max(bytes,256) : 0; }
    public boolean has(Input input) { return ranges.containsKey(input); }
    public Range range(Input input) { return ranges.get(input); }

    BiConsumer<Integer,ByteBuffer> writer(Input input, BiConsumer<Integer,ByteBuffer> submit) {
        var r = range(input);
        if (r==null) return null;
        return (offset,data) -> {
            if (offset<0 || offset>r.bytes()-data.remaining())
                throw new IllegalArgumentException("Invalid upload range for " + input);
            submit.accept(r.offset()+offset,data);
        };
    }
}
