# 6. Warm the leaves and carry a light

Hold a torch in a dark place, then switch to a soul torch without moving the camera. Both should illuminate the stone, but the color should change. A single brightness number cannot tell us what color to use. We need to know what the light is and where it is now.

![Warm light from the held torch.](../images/torch.png)

![The same lighting path with a soul torch.](../images/soul.png)

Continue with [lesson 5](../downloads/afterglow-5.zip). This chapter adds one file and changes two. The lighting pass already has a conditional block that could not run until now. We will follow that block from the new declarations to the pixel it changes.

## 1. Give a block an attribute

In `Afterglow/kavora/`, next to `surfaces.json`, create **`materials.json`**. Paste the following.

```json
{
  "defaults": {
    "leaf": 0
  },
  "rules": [
    {
      "blocks": [
        "#minecraft:leaves"
      ],
      "id": 2,
      "attributes": {
        "leaf": 1
      }
    },
    {
      "blocks": [
        "torch"
      ],
      "id": 3,
      "emissionColor": "#ff9b45"
    },
    {
      "blocks": [
        "soul_torch"
      ],
      "id": 4,
      "emissionColor": "#57ceff"
    }
  ]
}
```

In the previous lesson the game put a number on a **drawn face**. These rules apply to a **block state**, even if that block has no pixel on screen. The default creates a column called `leaf`. A block in the leaves tag gets 1 in that column, while stone keeps 0. The torch rules provide two emission colors. We will still have to compute the light reaching a particular point.

## 2. Ask for blocks around the camera

Open `kavora/pack.json`. Add `sections` and `blockMaterials` at the same level as `scene`. This is the complete manifest with both changes.

```json
{
  "api": 8,
  "id": "afterglow-1",
  "name": "Afterglow 01",
  "prelude": "common.glsl",
  "options": "options.json",
  "frame": "frame.json",
  "resources": "resources.json",
  "graph": "passes.json",
  "scene": "scene.json",
  "sections": {
    "x": 6,
    "y": 4,
    "z": 6
  },
  "blockMaterials": "materials.json"
}
```

Each section is 16 blocks wide, high and deep. The example covers a box 96 blocks across and 64 high. The box moves in whole sections. It is possible to see a tree beyond this box. We will leave those pixels with the lighting from the last lesson.

Open `kavora/resources.json`. The last three imports supply the cell grid, the state table and the moving lights. Here is the complete file with the new entries. The output images stay as they were.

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
    }
  ],
  "presentation": {
    "color": 8
  }
}
```

Save and reload. Importing `world.cells` makes the loader define `KV_INPUT_WORLD_CELLS`. Now open `kavora/programs/light.comp` and find `#ifdef KV_INPUT_WORLD_CELLS`. All the lines between this and the matching `#endif` are compiled into this version. The includes at the top supply the memory layouts and functions. There is no need to declare those buffers a second time.

## 3. Convert the hit into a block coordinate

Inside `main` find these lines.

```glsl
vec3 pos = viewEye + relative;
uvec2 cell = worldCell(ivec3(floor(pos + kvViewRay(uv) * .003)));
```

The depth reconstruction in lesson 2 gives us a point relative to the eye. `viewEye` moves the point into the local block window. The little step along the ray goes just inside the visible face. Without it, rounding a hit exactly on the wall could select air. On a thin model this is approximate, which is why we kept the face tag for water.

Inside the `worldResident(cell)` test, temporarily replace the line beginning `c += leaf` with the following assignment. Match the line even if the example omits spaces.

```glsl
c = vec3(leaf);
```

Stand beside a tree. Leaves should be white and the trunk black. Distant trees can keep their original color. When the cell isn't available the shader leaves that pixel alone. Restore the line that adds the evening tint.

## 4. Follow a torch to the wall

Move to the function `nearbyLights` near the top of `light.comp`. The `mobile` expression we placed in `frame.json` reaches this shader as `useMoving`. When no light list exists the function returns black. Otherwise `movingRange(p)` gives two indices for lights near this point.

```glsl
uint at = movingData.words[i];
vec4 lamp = movingRecord(at);
vec3 d = lamp.xyz - p;
float d2 = dot(d, d);
```

The first read finds a record. The second gives the light's position and strength. `dot(d,d)` is the squared distance. Follow the return contribution to `movingRecord(at+4u).rgb`. This is where a warm torch and a blue soul torch acquire different colors. See [the complete light record](../reference/world/lights.md).

## 5. Change the falloff

Find `.5+d2` in the denominator of `strength`. Try `2.0+d2`. When the wall is close, the extra 1.5 makes a large difference. When it is ten blocks away, adding 1.5 to about 100 barely matters. Test a torch beside a wall and walk backwards. Restore the original value and put the torch away.

The lesson uses an inexpensive distance falloff without an occlusion test. A held light can reach through a thin partition. In [lesson 7](07-shadows.md) we'll tackle a different occlusion question. Can this point see the sun?

[Download the completed lesson](../downloads/afterglow-6.zip).
