# Scene attachments

```glsl
layout(location=1) out float skyLight;
```

**Written by**  A scene fragment program during a game draw.\
**Read by**  Graph programs through `attachment.<name>` after the draw.

## Declare and write

In the [scene file](../programs/scene-programs.md), give the extra image a format and list its name in the program's `targets`. The list determines the fragment output location.

```json
{
  "attachments": {
    "skyLight": {
      "format": "r32f"
    }
  },
  "programs": {
    "opaque": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "targets": [
        "skyLight"
      ]
    }
  }
}
```

Location 0 remains the main color. The first additional target receives location 1, the next location 2 and so on. Write every output on every surviving path through `main`. A discard suppresses all outputs for the fragment.

```glsl
layout(location=0) out vec4 sceneColor;
layout(location=1) out float skyLight;

void writeTerrain(vec4 surface, vec2 lightUV) {
    sceneColor = surface;
    skyLight = clamp(lightUV.y, 0.0, 1.0);
}
```

Call `writeTerrain(surface, lightUV)` from your fragment `main` after the alpha test. Supply the shaded color and normalized light coordinates.

An attachment is cleared on first use. Subsequent writers to the same target can preserve earlier pixels. Use separate targets if you need to keep both values where geometry overlaps. Integer targets need integer outputs and cannot use color blending.

## Import and read

```json
{
  "imports": {
    "skyLight": {
      "binding": 2,
      "source": "attachment.skyLight",
      "missing": "zero",
      "valid": "hasLight"
    }
  }
}
```

```glsl
layout(binding=KV_BIND_SKY_LIGHT) uniform sampler2D lighting;
layout(push_constant) uniform Push { int hasLight; };
```

Supply one integer push constant on the consuming pass. Then read `hasLight != 0 ? texelFetch(lighting, p, 0).r : 0.0`. See the [working shader](../../../../examples/shaderpacks/layers/kavora/programs/light.comp).

Here is the complete consuming operation.

```json
{
  "name": "light",
  "program": {
    "stages": {
      "compute": "light.comp"
    }
  },
  "work": [
    "w/8",
    "h/8"
  ],
  "push": [
    {
      "type": "i32",
      "value": "hasLight"
    }
  ]
}
```

## No draw this frame

A capture that is required by a running program normally has to exist. `missing:"zero"` allows a missing capture and supplies a **1 × 1 zero texture**. A screen-sized integer fetch into that placeholder is invalid. Test the availability flag first or sample with normalized coordinates. A real black image is still a valid capture. The loader cannot supply an early `valid` flag for a capture that will only be produced at a later scene boundary.

## Hand targets

The hand draws to a separate display-sized color and depth pair. Read `hand.color` and `hand.depth` after the hand stage. The color includes coverage, and the reversed depth clears to zero. The hand projection differs from the world projection. See [foreground compositing](../output/presentation.md) for the correct blend.
