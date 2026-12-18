# Compute programs

```glsl
layout(local_size_x=8, local_size_y=8, local_size_z=1) in;
```

**Valid in**  A graph operation with `program.stages.compute`.\
**Inputs**  Graph descriptors, optional push constants, global invocation IDs.\
**Outputs**  Writable storage images and storage buffers.

## Schedule a dispatch

```json
{
  "name": "downsample",
  "program": {
    "stages": {
      "compute": "downsample.comp"
    }
  },
  "work": [
    "w/16",
    "h/16"
  ]
}
```

`work` counts groups along one, two or three axes. Omitted axes default to 1. The two expressions above cover a **half-resolution** image when the local size is 8 × 8. For an input 1,281 pixels wide the half-size target has 641 columns. The dispatch launches 81 groups, or 648 columns, so seven columns must exit.

## Match the image size

Declare these resources alongside the other outputs in the pack.

```json
{
  "imports": {
    "base": {
      "source": "view.color",
      "binding": 0
    }
  },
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
      "sampled": 5
    }
  ]
}
```

Place the following program in `kavora/programs/downsample.comp`. If the compute prelude already declares the workgroup or a sampler, keep only one declaration.

```glsl
layout(local_size_x=8,local_size_y=8) in;
layout(binding=KV_BIND_BASE) uniform sampler2D base;
layout(binding=4,rgba16f) uniform writeonly image2D halfSize;
void main() {
    ivec2 p=ivec2(gl_GlobalInvocationID.xy);
    ivec2 size=imageSize(halfSize);
    if (any(greaterThanEqual(p,size))) return;
    vec2 uv=(vec2(p)+0.5)/vec2(size);
    imageStore(halfSize,p,textureLod(base,uv,0.0));
}
```

A later pass reads `layout(binding=5) uniform sampler2D smallImage;`. Half resolution changes the image dimensions. Its normalized UV domain stays the same.

## Synchronization and sampling

A zero work axis skips the dispatch. A negative axis is invalid. If a workgroup uses shared memory, keep invocations that fall outside the image alive until all required workgroup barriers have executed. Returning early in the program above is safe because it has no such barrier. A workgroup barrier cannot make results from arbitrary other groups available. Use a second pass for that dependency.

In compute, use `textureLod` for an explicit mip level or `texelFetch` for an exact integer coordinate. If a port relies on neighboring fragment derivatives or hardware blending, consider [a graphics pass](graphics.md).
