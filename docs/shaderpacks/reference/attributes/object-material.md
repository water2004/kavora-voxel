# ObjectMaterial

```glsl
in uvec4 ObjectMaterial;
```

**Valid programs**  `actor` and `hand` scene vertex shaders.\
**Format**  `RGBA32_UINT`. No mesh import required.

```json
{
  "programs": {
    "hand": {
      "vertex": "hand.vsh",
      "fragment": "hand.fsh",
      "attributes": [
        "ObjectMaterial"
      ]
    }
  }
}
```

| Component | Meaning |
| --- | --- |
| `x` | Texture identifier for the source draw. |
| `y` | Identifier for the original render pipeline. |
| `z` | Draw flag word, including feature and available vertex attributes. |
| `w` | Bit representation of the floating-point alpha cutoff. A negative cutoff indicates a test that cannot be expressed as a numeric threshold. |

## Recover the cutoff

```glsl
layout(location=8) flat out float numericCutoff;
// In main
numericCutoff = uintBitsToFloat(ObjectMaterial.w);
```

`float(ObjectMaterial.w)` would convert the integer's magnitude. Use `uintBitsToFloat` to preserve the bit pattern. In the fragment program, use the numeric rule only when `numericCutoff >= 0.0` and when it matches the source material's coverage semantics.

A texture identifier can classify a draw. It is **not** a sampler index. To read the texture in a graph program, request `modelTextures` and use [the captured model texture channel](../world/meshes.md).
