# 7. Draw the world from the sun

Stand beside a wall and look down at the ground. Turn until the wall leaves the screen. Its shadow should stay. The depth image in lesson 3 can never answer this question because the blocker is no longer visible to the camera. We need another view.

![The test platform before adding the terrain shadow draw.](../images/new-platform.png)

![The same view with terrain shadows.](../images/new-shadows.png)

Start with [lesson 6](../downloads/afterglow-6.zip). Set the clock to `/time set 3200`. Draw a small shadow map first so we can inspect it independently of its effect on the world.

## 1. Reserve depth and request geometry

Open `Afterglow/kavora/resources.json`. Two more imports join the existing ones. The terrain input supplies quads from resident sections. The block atlas lets a cutout face cast a shadow only where its texture covers the surface.

Add a depth image at binding 13 to `images`. A depth attachment records the nearest surface that wins a depth test. A later lighting pass can sample that same image. Here is the completed file.

```json
{
  "imports": {
    "base": {
      "source": "view.color",
      "binding": 0
    },
    "depth": {
      "source": "view.depth",
      "binding": 1
    },
    "camera": {
      "source": "frame.camera",
      "binding": 2
    },
    "controls": {
      "source": "pack.parameters",
      "binding": 3
    },
    "surface": {
      "source": "attachment.surface",
      "binding": 11,
      "missing": "zero",
      "valid": "hasSurface"
    },
    "before": {
      "source": "opaque.color",
      "binding": 12,
      "missing": "zero",
      "valid": "hasOpaque"
    },
    "cells": {
      "source": "world.cells",
      "binding": 32
    },
    "states": {
      "source": "world.states",
      "binding": 33
    },
    "moving": {
      "source": "scene.lights",
      "binding": 34
    },
    "terrain": {
      "source": "terrain.mesh",
      "binding": 35
    },
    "atlas": {
      "source": "game.blocks",
      "binding": 36
    }
  },
  "images": [
    {
      "binding": 4,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 5
    },
    {
      "binding": 6,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 7,
      "size": [
        "w/4",
        "h/4"
      ]
    },
    {
      "binding": 8,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    },
    {
      "binding": 9,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 10
    },
    {
      "binding": 13,
      "format": "depth32f",
      "size": [
        "1024",
        "1024"
      ],
      "usage": [
        "depth",
        "sampled"
      ],
      "sampler": "nearest"
    }
  ],
  "presentation": {
    "color": 8
  }
}
```

## 2. Make one projection for the writer and reader

Open `kavora/programs/sun.glsl` from lesson 5. It contains one function.

```glsl
vec3 sunClip(vec3 p, vec2 sun) {
    return vec3(p.z / 56.0, dot(p.xy, vec2(-sun.y, sun.x)) / 56.0,
                0.5 + dot(p.xy, sun) / 256.0);
}
```

The input is relative to the eye. Think of a sheet perpendicular to sunlight. The first two numbers say where a point lands on that sheet. The third tells us how far towards the sun the point is. Two points on the same light ray have the same first two coordinates. The **larger** third value is closer to the sun.

The first two coordinates span −1 to 1, so a scale of 56 gives this map a width of 112 blocks. The lesson uses one small orthographic view. A wider view at the same resolution makes each texel cover more ground.

## 3. Draw a quad per instance

Under `kavora/programs/` create **`sun.vert`** and **`sun.frag`**. Use the complete files in the lesson browser. In `sun.vert` follow the branch after `#else` that includes `api/terrain.glsl`. Here is the important part of its position calculation.

```glsl
ivec3 section;
uint layer;
if (!terrainQuad(index, section, layer) || layer == TERRAIN_TRANSLUCENT) return;
TerrainVertex v = terrainVertex(index, corner ^ (corner >> 1u));
vec3 relative = vec3(section * 16 - viewOrigin) + v.position - viewEye;
gl_Position = vec4(sunClip(relative, pc.sun), 1.0);
```

Each instance selects a slot. Some slots are padding. The first line of `main` sends an invalid instance outside the clip volume before we return. Four invocations read corners in the order 0, 1, 3, 2 so a triangle strip covers the face. The subtraction inside the integer conversion keeps small details stable far from the origin.

In `sun.frag` look for `if (a < cutoff) discard;`. Without this line the transparent corners of leaves would block light as if the whole square were solid.

## 4. Schedule the new view

In `kavora/passes.json` insert this operation **at the beginning** of the array. Leave `light` immediately after it.

```json
{
  "name": "land",
  "program": {
    "stages": {
      "vertex": "sun.vert",
      "fragment": "sun.frag"
    },
    "graphics": {
      "topology": "triangleStrip",
      "depth": {
        "target": 13,
        "load": "clear",
        "clear": 0,
        "compare": "greater"
      }
    }
  },
  "push": [
    {
      "type": "f32",
      "value": "-sin(sunAngle)"
    },
    {
      "type": "f32",
      "value": "cos(sunAngle)"
    }
  ],
  "work": [
    "4",
    "terrainSlots"
  ]
}
```

The same sun direction that came through the compute settings now arrives at the vertex program as two adjacent floats. This is a [push constant](../reference/uniforms/push.md). With `greater` and a clear value of zero, the draw keeps the closest blocker along each ray. The work array now counts vertices and instances. There is no division by eight.

Inside the existing `light` operation, add a `defines` array containing `COURSE_SHADOW` beside `push`. This enables the matching branch in `kavora/programs/light.comp`. Save the edits.

Compare your updated `light` object with this complete operation. In particular, `defines` goes on the operation, outside `program`.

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
      "value": "hasSurface"
    }
  ],
  "defines": [
    "COURSE_SHADOW"
  ]
}
```

Reload with **R**.

## 5. Read the map as a picture

In `light.comp` replace the last store with this temporary view. Here `p` is the render pixel from `main`.

```glsl
vec2 debugUV = (vec2(p) + 0.5) / vec2(viewSize);
float blocker = textureLod(shadowMap, debugUV, 0.0).r;
imageStore(litGround, p, vec4(vec3(blocker), 1.0));
```

![A diagnostic view of the light-space depth image. Bright pixels are closer to the light.](../images/shadow-map.png)

Restore the last store. Find `visibility`. It projects a visible point with the same `sunClip` function, converts XY to UV and reads nine nearby depth values. A sample blocks sunlight if it is closer to the sun than the receiver. The small depth allowance compensates for rounding and slope.

## 6. Test the two common mistakes

Temporarily remove the depth allowance. Tiny stripes on the lit side of a slope are the surface shadowing itself. Make the allowance too large and a shadow separates from the wall that casts it. Restore the lesson value. Then walk across the projection boundary. The effect fades near the edge because this map has finite coverage.

[Download lesson 7](../downloads/afterglow-7.zip) or [add a moving shadow](08-models.md).
