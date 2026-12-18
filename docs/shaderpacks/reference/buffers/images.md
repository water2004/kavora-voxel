# Storage and sampled images

**Location**  `resources.images[]`\
**Used by**  Graph programs. A scene program can also receive an explicitly exposed sampled view.

```json
{
  "images": [
    {
      "binding": 4,
      "format": "rgba16f",
      "size": [
        "w/2",
        "h/2"
      ],
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 5,
      "sampler": "linear"
    }
  ]
}
```

This declaration allocates **one** half-resolution image. Pass A can write to binding 4. Pass B can read the same texels through binding 5 with linear filtering.

```glsl
// Pass A
layout(binding=4, rgba16f) uniform writeonly image2D halfColor;
// imageStore(halfColor, p, vec4(rgb, 1.0));
```

```glsl
// Pass B
layout(binding=5) uniform sampler2D smallColor;
// vec3 upsampled = textureLod(smallColor, uv, 0.0).rgb;
```

## How usage changes the declaration

| Usage | Primary binding | Additional binding |
| --- | --- | --- |
| `storage` | `image2D` or `image3D` with matching layout format | None |
| `sampled` | A sampler | None |
| Both | Storage image | Set `sampled` to a second number |
| `color` or `depth` | Target number in [graphics state](../programs/graphics.md) | Combine with `sampled` to read the result |
| `transferSrc`, `transferDst` | Allows [copies](../programs/control.md) in the specified direction | Also declare a view or attachment use |

Reading a neighborhood through 5 while writing it through 4 in one pass creates a race. Use a second image for the destination. Different bindings do not make two copies of the data.

## Sizes

The default size is the render size, `w` by `h`. Two or three positive expressions determine the extent. Fractional dimensions round up. When the full width is 1279, `w/2` allocates 640 columns. Check against `imageSize` in the shader. Choose `outW` and `outH` for display-sized work. A graphics attachment must be two-dimensional.

`when` and `size` are evaluated before scene capture. Keep disabled resources out of all active consumers. A condition on an image does not rewrite the shader.

## Formats

| Texel type | Formats | GLSL sampled / storage type |
| --- | --- | --- |
| Normalized | `r8`, `rg8`, `rgba8`, `rg16`, `rgba16` | `sampler2D` / `image2D` |
| Float | `r16f`, `rg16f`, `rgba16f`, `r32f`, `rgba32f` | `sampler2D` / `image2D` |
| Unsigned | `r32ui`, `rg32ui`, `rgba16ui`, `rgba32ui` | `usampler2D` / `uimage2D` |
| Depth | `depth16`, `depth32f` | `sampler2D`, no storage or color use |

For 3D images use the corresponding `3D` type. An explicit storage layout such as `rgba16f` must match the resource format. For integer IDs choose `nearest` and read integer texels. Linear filtering would manufacture values that no surface wrote.

`linear` is the default. It and `nearest` clamp to edge at the base level. `periodic` repeats, `longitude` repeats horizontally and clamps vertically, and `mipmapped` uses supplied mip levels. Adding a sampled view does not create a mip chain. See [static textures](assets.md) for file order.
