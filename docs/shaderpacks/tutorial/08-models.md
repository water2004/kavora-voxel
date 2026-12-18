# 8. Add moving objects to the shadow map

Find an animal standing beside a sunlit wall. The wall already casts a shadow. An animal can walk through the same patch of light without changing the shadow map at all. Minecraft draws its skin and moving legs separately from the block mesh we used in lesson 7.

We can draw those triangles into the depth image we already have. The important part is keeping the wall in that image when the second draw starts.

Start with [the terrain shadow pack](../downloads/afterglow-7.zip). Keep the camera near the animal while you make the edits. Use daylight and an open patch of ground.

## 1. Capture a model and its texture

Open `Afterglow/kavora/pack.json`. The two additions go at the top level, alongside `sections`. Choose `actorRadius` to request nearby models and `modelTextures` to ask for their base textures. This lesson uses a radius of 24 blocks.

Here is the complete `kavora/pack.json` with the new capture settings.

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
  "blockMaterials": "materials.json",
  "actorRadius": 24,
  "modelTextures": [
    "Sampler0"
  ]
}
```

In `kavora/resources.json` add a new import named `actors` with source `scene.actors` and binding 37. This is a stream of current draw records and vertices. The shader also needs to know which of the game's samplers belongs to each draw. That is why the manifest requests `Sampler0`.

To see where `actors` belongs, compare the `imports` section in this completed `kavora/resources.json` with yours. Neither the image list nor the final color changes.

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
    },
    "actors": {
      "source": "scene.actors",
      "binding": 37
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

In this case the named texture is part of a model draw, so its handle is valid only during the current frame. Storing yesterday's texture handle in a light cache can make an unrelated texture appear on a new model.

## 2. Preserve the sun's first draw

Open `kavora/passes.json`. Locate the first object, `land`. Insert the following object between `land` and `light`. Save the commas separating all three objects. The same two program files will now be compiled with `DYNAMIC` defined.

```json
{
  "name": "models",
  "defines": [
    "DYNAMIC"
  ],
  "program": {
    "stages": {
      "vertex": "sun.vert",
      "fragment": "sun.frag"
    },
    "graphics": {
      "topology": "triangles",
      "depth": {
        "target": 13,
        "load": "load",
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
    "3",
    "actorTriangles"
  ]
}
```

`load` is the crucial difference. It starts from the solar depth already recorded for the terrain. The same `greater` comparison lets a closer animal replace the wall's depth only where the two overlap. Both draws need the exact same sun direction.

Three vertices now form a triangle, and one instance draws one triangle. The variable `actorTriangles` gives the total. The stream can be empty, so keep `land` as the operation responsible for clearing the image.

## 3. Follow one triangle to its owner

Open `kavora/programs/sun.vert` and find `#ifdef DYNAMIC` inside `main`. This is the code the new draw enables. The global triangle number is `gl_InstanceIndex`. Each draw record tells us which triangle it starts at.

Imagine draw A starts at triangle 0, B starts at 12 and C starts at 18. Triangle 15 belongs to B. Within B it is triangle 3. The loop in the vertex program performs that search by repeatedly halving the remaining interval.

```glsl
ActorDraw draw = actorDraw(lo);
uvec3 ids = triangleVertices(draw, index - draw.firstTriangle);
ActorVertex v = actorVertex(ids[corner]);
vec3 relative = v.position;
```

The helper accounts for the original topology. The position already contains the pose of the moving limb and is already relative to the eye. Applying `section * 16` as we did for terrain would move it a second time.

Look immediately above `triangleVertices` in the complete file. The example skips blended, outline and secondary draws. Including all of them would turn some decorations and outlines into solid blockers.

## 4. Test the skin's alpha channel

Find `actorTexture(lo, KV_TEXTURE_Sampler0)` in `sun.vert`. That unsigned texture handle reaches `sun.frag` without interpolation. Open `kavora/programs/sun.frag` beside the vertex shader.

```glsl
float a = modelSampleLod(handle, uv, 0.0, vec4(1.0)).a;
if (a < cutoff) discard;
```

An unavailable texture uses the fallback value. Here the fallback is white with alpha one, so a missing mask can leave an opaque silhouette. A production pack may choose to exclude an unrecognized material.

## 5. Check the result in motion

Press **R**. Walk around the wall and watch the animal cross the sunlit patch. The wall's shadow should stay in place. Temporarily change only the second draw's load action to `clear`. On a frame where the animal is drawn, the terrain shadow should disappear. Restore `load`.

If the animal appears to lag behind its shadow, temporarily display the light-space image from lesson 7. A lag already visible in that image points to geometry or transforms. A correct shadow image followed by a trailing final picture points to later processing.

[Download lesson 8](../downloads/afterglow-8.zip) · [Continue with motion and history](09-history.md)
