package dev.voxel.world;

import dev.voxel.vk.WorldGrid;
import dev.voxel.vk.MaterialSpec;
import dev.voxel.vk.PackSpec;
import dev.voxel.vk.Input;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.function.BiConsumer;

/** Independent descriptor ranges in one allocation, chosen by the pack.
 * Producers see offsets relative to their own binding only. */
public final class WorldInputs {
    public record Range(int offset,int bytes) {}
    private final HashMap<Input,Range> ranges = new HashMap<>();
    private int bytes;
    final WorldGrid grid;
    final MaterialSpec.Rule[] rules;
    final ByteBuffer attributes;
    public final boolean captureCells;
    public final boolean active;

    public WorldInputs(PackSpec spec) {
        rules = spec.materials.rules;
        attributes = spec.reads(Input.blockModels) ? spec.materials.table() : null;
        grid = spec.sections!=null ? spec.sections : new WorldGrid(1,1,1);
        add(spec,Input.voxels,VoxelWorld.bytes(grid));
        if (attributes!=null) add(spec,Input.blockModels,Math.addExact(OpticalPalette.BYTES,attributes.remaining()));
        add(spec,Input.voxelIndex,VoxelBricks.bytes(grid));
        add(spec,Input.precipitation,RainColumns.bytes(grid));
        add(spec,Input.areaSources,LavaSurfaces.bytes(grid));
        add(spec,Input.emitterBricks,LightBricks.BYTES);
        captureCells = has(Input.voxels) || has(Input.voxelIndex) || has(Input.areaSources);
        active = bytes!=0 || spec.distant() || spec.reads(Input.lights);
    }

    private void add(PackSpec spec,Input input,int length) {
        if (!spec.reads(input)) return;
        ranges.put(input,new Range(bytes,length));
        // 256 is the largest permitted Vulkan minStorageBufferOffsetAlignment.
        bytes = Math.addExact(bytes,Math.addExact(length,255)&~255);
    }

    // A lights-only pack still needs a valid descriptor with no visible emitters.
    public int bytes() { return active ? Math.max(bytes,256) : 0; }
    public void validate(long maxRange,long maxAllocation) {
        if (bytes()>maxAllocation) throw new IllegalArgumentException("World streams exceed maxMemoryAllocationSize");
        for (var entry:ranges.entrySet()) if (entry.getValue().bytes()>maxRange)
            throw new IllegalArgumentException(entry.getKey().path()+" exceeds maxStorageBufferRange");
    }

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
