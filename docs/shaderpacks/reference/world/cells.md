# world.cells and world.states

```glsl
uvec2 worldCell(ivec3 p);
bool worldResident(uvec2 cell);
uint worldState(uvec2 cell);
uint worldMaterial(uvec2 cell);
```

**Available in**  Graph shaders through [api/world.glsl](../../../../src/main/resources/voxel/api/world.glsl).\
**Coordinates**  Whole blocks relative to `viewOrigin`. The window is aligned to 16-block sections.

## Allocate a window

In `kavora/pack.json` add a section window. This particular choice spans 96 × 64 × 96 blocks. The three counts are dimensions, not radii.

Add this member to the manifest.

```json
{
  "sections": {
    "x": 6,
    "y": 4,
    "z": 6
  }
}
```

In `kavora/resources.json` add the three imports shown below.

```json
{
  "imports": {
    "camera": {
      "binding": 2,
      "source": "frame.camera"
    },
    "cells": {
      "binding": 32,
      "source": "world.cells"
    },
    "states": {
      "binding": 33,
      "source": "world.states"
    }
  }
}
```

Include the two public headers after your camera block in the graph shader.

```glsl
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
#include "api/world.glsl"
```

The world header supplies the buffer declarations under the standard input macros. Avoid declaring another block at 32 or 33.

## Look up a visible block

```glsl
bool materialAt(vec2 uv, float z, out uint tag) {
    if (z <= 0.0) return false;
    vec3 point = viewEye + kvViewPosition(uv, z);
    ivec3 p = ivec3(floor(point + 0.003 * kvViewRay(uv)));
    uvec2 cell = worldCell(p);
    if (!worldResident(cell)) return false;
    tag = worldMaterial(cell);
    return true;
}
```

A hit on a block boundary may round to the air in front of it. The small step into the surface reduces that error on solid terrain. Thin and offset geometry can still land in the neighboring cell. If identity matters at a silhouette, capture a tag during the actual draw.

`worldState` indexes the state table for this generation. `worldMaterial` is the ID assigned by [your material rules](../../how-to/materials.md). The five-bit terrain surface tag is a separate namespace. Keep persistent state handles only while `worldGeneration` is unchanged.

## Update a cache

On rebuild initialize the cache. On later frames, loop from zero to `worldChangeCount()` and call `worldChangedSection(i)` for the local block origin of each replacement. Recheck residency before writing new contents. An invalidated page must lose the old samples even when the new section contains no geometry.

`worldSectionRevision(p)` lets a cache compare a stored revision to the current section. See [the full accessor list](../symbols.md) for page addressing, biome samples and sky light.
