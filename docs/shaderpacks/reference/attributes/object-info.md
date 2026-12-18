# ObjectInfo

```glsl
in uvec4 ObjectInfo;
```

**Valid programs**  `actor` and `hand` scene vertex shaders.\
**Format**  `RGBA32_UINT`. Four unsigned integers per vertex. No mesh import required.

```json
{
  "programs": {
    "actor": {
      "vertex": "actor.vsh",
      "fragment": "actor.fsh",
      "attributes": [
        "ObjectInfo"
      ]
    }
  }
}
```

| Component | Meaning |
| --- | --- |
| `x` | Owner category. An entity, a block entity, or no recognized owner. |
| `y` | Type identifier for that owner. |
| `z` | Item identifier when an item context is available. |
| `w` | Game item display context ID. |

## Distinguish a particular item

Declare the input and an unused `flat out uint` varying in the vertex shader. The item can appear in several display contexts. Compare the item ID separately from the owner type.

```glsl
layout(location=8) flat out uint isTorch;
// In main
isTorch = ObjectInfo.z == KV_ID("minecraft:torch") ? 1u : 0u;
```

Match it with `layout(location=8) flat in uint isTorch;` in the fragment stage. Keep the original shading path for fragments without a recognized owner or item. A custom batch can contain drawable vertices with no usable identity. `ObjectInfo.y` distinguishes types, so two entities of one type can have equal values. For a particular instance, see [ObjectKey](object-key.md).
