package dev.kavora.shaders.world;

import dev.kavora.shaders.vk.Input;
import dev.kavora.shaders.vk.MaterialSpec;
import dev.kavora.shaders.vk.PackSpec;
import dev.kavora.shaders.vk.WorldGrid;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Requested scene streams. Dense pages share an allocation. Variable
 * tables and deltas grow independently, without invalidating page offsets. */
public final class WorldInputs {
    public record Range(int offset,int bytes) {}
    private final HashMap<Input,Range> ranges = new HashMap<>();
    private int bytes;
    final WorldGrid grid,regionGrid;
    final PackSpec.BiomeRule[] biomes;
    final MaterialSpec.Rule[] rules;
    final ByteBuffer attributes;
    private final HashMap<Input,SceneStream> streams=new HashMap<>();
    final SceneStream states, geometry, region;
    public Map<Input,SceneStream> streams() { return Map.copyOf(streams); }
    public int geometryWords() { return geometry==null ? 0 : geometry.bytes()/4; }

    private SceneStream stream(PackSpec spec,Input input) {
        if (!spec.reads(input)) return null;
        var stream=new SceneStream();
        streams.put(input,stream);
        return stream;
    }

    private int generation;
    public int generation() { return generation; }

    void beginGeneration() {
        generation++;
        if (states!=null) {
            states.reset();
            states.append(attributes.remaining()).put(attributes.duplicate());
        }
        if (geometry!=null) geometry.reset();
    }

    public final boolean captureCells;
    public final boolean active;
    final boolean heldLights;

    public WorldInputs(PackSpec spec) {
        rules = spec.materials.rules;
        biomes = spec.biomes;
        regionGrid = spec.region;
        region = stream(spec,Input.region);
        states = stream(spec,Input.states);
        geometry = stream(spec,Input.blockGeometry);
        attributes = states!=null ? spec.materials.table() : null;
        grid = spec.sections!=null ? spec.sections : new WorldGrid(1,1,1);
        add(spec,Input.cells,VoxelWorld.bytes(grid));
        add(spec,Input.precipitation,RainColumns.bytes(grid));
        captureCells = has(Input.cells);
        heldLights = spec.reads(Input.lights);
        active = !streams.isEmpty() || bytes!=0 || spec.distant() || heldLights;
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
