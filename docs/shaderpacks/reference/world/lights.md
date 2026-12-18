# scene.lights

```glsl
uvec2 movingRange(vec3 p);
vec4 movingRecord(uint i);
```

**Available in**  Graph shaders with `pack.sections` and the `scene.lights` import.\
**Coordinates**  `p` is a position relative to the near window in blocks.\
**Header**  [api/lights.glsl](../../../../src/main/resources/voxel/api/lights.glsl)

## Connect the light list

Add an alias named `lamps` for `scene.lights` to `resources.imports`. Include `api/lights.glsl` after [the world header](cells.md). Send the post-capture scalar `mobile` to a shader parameter or gate the pass with `when`. Check `mobile` before traversing the list.

Merge the following import into `kavora/resources.json`.

```json
{
  "imports": {
    "lamps": {
      "binding": 34,
      "source": "scene.lights"
    }
  }
}
```

```glsl
vec3 lightAt(vec3 p) {
    if (!worldContains(ivec3(floor(p)))) return vec3(0);
    uvec2 range = movingRange(p);
    vec3 result = vec3(0);
    for (uint i = range.x; i < range.y; ++i) {
        uint at = movingData.words[i];
        vec4 lamp = movingRecord(at);
        vec4 emission = movingRecord(at + 4u);
        vec3 delta = lamp.xyz - p;
        result += emission.rgb * lamp.w / (1.0 + dot(delta, delta));
    }
    return result;
}
```

The range identifies entries in an index list. Each entry contains a **word offset**. Passing `i` directly to `movingRecord` treats the index as a record. It can produce a plausible color in one cell and nonsense in the next.

## Interpret one record

| Word offset | XYZ | W |
| --- | --- | --- |
| `at` | Current local position | Light level divided by 15. Zero for a removed emitter |
| `at + 4u` | Emission color scaled by power | Influence radius |
| `at + 8u` | Previous local position | Signed history information for changes |

The example uses a simple falloff to inspect the data. For a shaded surface, include radius attenuation, angular response and occlusion. Static torches in the terrain use the block state and [material rules](../../how-to/materials.md). Counting a held light in both your forward shader and a later lighting pass doubles its contribution.
