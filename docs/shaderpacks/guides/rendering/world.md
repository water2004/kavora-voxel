# Keep a world cache aligned while moving

A renderer can look correct at a fixed viewpoint while showing stripes of stale blocks after walking one section. Test a moving camera as early as possible.

## Convert coordinates once

| Source | Space | Conversion |
| --- | --- | --- |
| `kvViewPosition(uv,z)` | Eye-relative world axes | Add `viewEye` for a near-window point |
| `worldCell(p)` | Near-window blocks | Add `viewOrigin` for the absolute cell |
| `terrainVertex` | Local to an absolute 16-block section | `vec3(section*16-viewOrigin)+v.position-viewEye` |
| `actorVertex` | Eye relative | Apply the world camera or a light transform directly |
| `handVertex` | First-person view model | Use `handVP` |
| `terrain.octree` | Absolute blocks and chunks | Compute the integer address before sampling |

A useful diagnostic colors a point by its absolute cell modulo 16. The pattern should stay attached to the wall when the camera crosses a section boundary. Work in integers before subtracting large anchors, especially near negative coordinates.

## Query a distant column

Import `terrain.octree` and include [api/distant.glsl](../../../../src/main/resources/voxel/api/distant.glsl) with the camera available. For a valid absolute block position, query coverage and then its page.

```glsl
bool topOfColumn(ivec3 block, out float top) {
    if (!terrainAvailable()) return false;
    int page = terrainPage(block.xz >> 4);
    if (page < 0) return false;
    uvec3 column = skyProjection(page, block.xz);
    if (columnKind(column) == 0) return false;
    top = columnTop(column);
    return true;
}
```

A highest-surface sample cannot describe the space below a bridge. Use `octantAt` for occupied intervals and `terrainSample` for detailed surface information. `Octant.level` controls traversal width and `lod` controls available detail. They need not match. Check [the signatures](../../reference/symbols.md) before skipping an empty span.

## Validate cache lifetime

1. Start at a known wall, fly across the near boundary, then return. Compare against a camera that was stationary at the end point.
2. Follow replacements and removals from [region updates](../../reference/world/regions.md). Test a world unload and reset cached state IDs when `worldGeneration` changes.
3. For [terrain updates](../../reference/world/meshes.md), distinguish an empty valid section from a removal and invalidate stale triangle counts.
4. Test a bridge with water visible underneath. Confirm that the lower interval survives and an unloaded page does not become a vertical wall.
