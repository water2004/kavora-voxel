# Block geometry and region updates

These two inputs solve different parts of a software tracer. `world.geometry` describes the local shape for a block state. `world.region` delivers changed state handles for a larger space maintained by the pack.

## Inspect a block model

Add a `world.geometry` import alongside [the cell and state imports](cells.md). Use the same `api/world.glsl` include.

Merge this entry into the resource file.

```json
{
  "imports": {
    "geometry": {
      "binding": 34,
      "source": "world.geometry"
    }
  }
}
```

```glsl
bool insideOutline(uvec2 cell, vec3 localPoint) {
    if (!worldResident(cell)) return false;
    uint id = worldState(cell);
    uvec2 range = worldStates[id].shapes.xy;
    for (uint i = 0u; i < range.y; ++i) {
        BlockBounds box = stateBounds(range, i);
        if (all(greaterThanEqual(localPoint, box.lo)) &&
            all(lessThan(localPoint, box.hi))) return true;
    }
    return false;
}
```

`localPoint` is relative to the block's lower corner. The code uses the outline range. Substitute `.zw` for collision. Dynamic shapes can depend on neighbors and supply no canonical boxes. Decide how an unknown shape affects the particular query before treating this result as occlusion.

For the actual baked faces, iterate `worldStates[id].mesh.y` quads. `stateQuad(id,i)` gives a word address. Use `quadPosition(q,corner)` and `quadUv(q,corner)` for corners 0 through 3. Canonical models include faces later culled by the renderer. Use [the resident mesh](meshes.md) for the submitted surface instead.

## Maintain a larger grid

Add a `region` grid of 16 × 8 × 16 sections to the manifest and an alias named `changes` for the `world.region` source to imports. Include `world.states`. This example spans 256 × 128 × 256 blocks. Only the updates arrive in this input. Allocate separate [pack storage](../buffers/assets.md) for the persistent result.

The manifest settings go in `kavora/pack.json`.

```json
{
  "region": {
    "x": 16,
    "y": 8,
    "z": 16
  }
}
```

In the resource file add this entry alongside the state import.

```json
{
  "imports": {
    "changes": {
      "binding": 40,
      "source": "world.region"
    }
  }
}
```

```glsl
// One invocation for each changed section. The two functions that
// maintain the cache are defined by your pack.
uint i = gl_GlobalInvocationID.x;
if (i >= regionChangeCount()) return;
RegionChange c = regionChange(i);
if (!regionPresent(c)) {
    invalidateSlot(c.slot);
    return;
}
for (uint j = 0u; j < 4096u; ++j)
    storeState(c.slot, j, regionState(c, j));
```

The example shows ownership. A larger implementation can allocate an entire workgroup per changed section. `regionChangeCount()` includes removals. A negative stream offset can alias near data. Always read through the accessor and never retain a change offset between frames.

Use `regionMinimum()` and the requested dimensions to validate absolute section coverage **before** `regionSlot(section)`. Two different world sections can map to the same ring slot. Clear the old tag on removal and replace it on reuse.
