# Image history

**Location**  `resources.images[].previous` and `publish`\
**Lifetime**  Between successful submissions in which the specified publisher ran.

```json
{
  "images": [
    {
      "binding": 11,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 12,
      "previous": 13,
      "samplePrevious": true,
      "publish": "resolve",
      "valid": "historyReady"
    }
  ]
}
```

```glsl
layout(binding=11, rgba16f) uniform writeonly image2D currentHDR;
layout(binding=13) uniform sampler2D previousHDR;
```

## Follow two frames

1. On the first frame `historyReady` is false. The pass named `resolve` writes **every** pixel through 11. A later pass can sample this result through 12.
2. Once that frame is submitted, its result becomes the read side. In the next frame, 13 reads that image and 11 writes the other one.
3. If `resolve` is skipped, the read side stays put. It may now be older than the previous camera matrix.

The loader rotates the two images. It does not copy old pixels into the write side. The default previous view has the primary type. `samplePrevious:true` requests a sampled view when the current primary binding is storage. Include `sampled` in `usage`.

## Get the validity flag into your shader

`historyReady` is a graph expression variable. Send it through [frame parameters](../uniforms/uniforms.md) or a [push constant](../uniforms/push.md). Combine it with camera continuity and your own rejection test.

```json
{
  "parameters": [
    "historyReady && hasPrevious && !mediumChanged",
    "0",
    "0",
    "0"
  ]
}
```

```glsl
layout(std140,binding=KV_BIND_CONTROLS) uniform Controls { vec4 policy; };
// Inside main(), for a pixel already known to be stationary
// if (policy.x > 0.0) rgb = mix(rgb, texelFetch(previousHDR, p, 0).rgb, 0.2);
```

This assumes an import named `controls` from `pack.parameters`. For moving pixels, reproject first and reject disocclusions. The [Layer Study resolve](../../../../examples/shaderpacks/layers/kavora/programs/resolve.comp) limits blending to stationary samples with matching depth.

## Cost and alternatives

At 1920 × 1080 each `rgba16f` side occupies about 15.8 MiB before allocation overhead. A sampled view of the current image adds no second array of texels. History does. For a pre-blur copy within a single frame choose [copy](../programs/control.md).
