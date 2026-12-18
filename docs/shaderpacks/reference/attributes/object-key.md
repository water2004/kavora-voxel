# ObjectKey

```glsl
in uvec4 ObjectKey;
```

**Valid programs**  `actor` and `hand` scene vertex shaders.\
**Format**  `RGBA32_UINT`. The interpretation depends on the owner category. No mesh import required.

```json
{
  "programs": {
    "actor": {
      "vertex": "actor.vsh",
      "fragment": "actor.fsh",
      "attributes": [
        "ObjectInfo",
        "ObjectKey"
      ]
    }
  }
}
```

An entity key contains the UUID words from low to high. A block entity carries its packed position in `xy`. For the latter, a graph consumer with an `ActorDraw` can use `actorBlockPos(draw)` from [actors.glsl](../../../../src/main/resources/voxel/api/actors.glsl). Treat the words as integers. Passing them through a floating-point color attachment can lose the low bits.

## Compare two known owners

```glsl
bool sameOwner(uint category, uvec4 key, uint oldCategory, uvec4 oldKey) {
    return category != 0u && category == oldCategory && all(equal(key, oldKey));
}
```

Use `ObjectInfo.x` for the category. Check the dimension and frame continuity separately. Two pieces of armor can belong to the same owner. To distinguish their materials, also check [ObjectMaterial](object-material.md). A key alone gives you no guarantee that the surface was visible in the previous frame.
