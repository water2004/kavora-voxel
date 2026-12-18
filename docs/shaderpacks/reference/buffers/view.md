# view.color and view.depth

```glsl
layout(binding=KV_BIND_COLOR) uniform sampler2D color;
layout(binding=KV_BIND_DEPTH) uniform sampler2D depth;
```

**Available in**  Graph programs. No replacement scene program is required.\
**Extent**  `w × h`, the render resolution.\
**Sampling**  Color uses linear filtering and clamp to edge. Depth uses nearest filtering.

```json
{
  "imports": {
    "color": {
      "binding": 0,
      "source": "view.color"
    },
    "depth": {
      "binding": 1,
      "source": "view.depth"
    }
  }
}
```

## What the samples mean

`view.color` is the RGBA8 main target at this point in the frame. With the default game shaders it already contains lighting. Treating it as albedo and multiplying by an entire lighting model a second time makes shadowed areas unnaturally dark.

`view.depth` is reversed window depth. The clear value is 0. Closer surfaces have larger values. The difference between two samples is **not a distance in blocks**. Use [inverse projection](../uniforms/camera.md) to measure a distance.

## Exclude the sky

Inside a compute invocation where `p` is a bounds-checked render pixel, try this diagnostic tint.

```glsl
float z = texelFetch(depth, p, 0).r;
vec3 rgb = texelFetch(color, p, 0).rgb;
if (z > 0.0) rgb *= vec3(0.65, 0.85, 1.0);
```

The sky keeps its original color. Some particles may also keep it. A fragment that changes color without writing depth leaves the earlier depth in this texture.

If the output resolution differs from the view size, compute normalized UV from the output pixel center and use `textureLod(depth, uv, 0.0)`. Using an output pixel index directly in `texelFetch` can address outside the smaller texture.

## Before and after water

With a translucent scene boundary, the same declaration can see different contents in the two graph segments. For a stable background after the water draw, use [opaque snapshots](opaque.md). For an earlier graph result you intend to overwrite, use a [copy](../programs/control.md).
