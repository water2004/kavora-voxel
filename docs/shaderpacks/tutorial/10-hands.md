# 10. Keep the hand sharp and install the pack

Hold a spyglass in the off hand and leave the main hand empty. Walk past a dark wall into the light. The stone is part of the world our camera moves through. The spyglass follows a different projection. Reusing a piece of the wall as its previous color makes the hand look translucent or noisy.

![The first-person hand and spyglass drawn over the finished world.](../images/hands.png)

Start from [lesson 9](../downloads/afterglow-9.zip). We will leave the existing temporal filter alone and give the hand a separate output at display resolution.

## 1. Take responsibility for the hand

Open `Afterglow/kavora/pack.json`. Add an object called `host` at the end of the manifest. Inside it create an array named `owns`. The only item in the array is the string `layer.hand`. Here is the complete file.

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
  ],
  "jitter": [
    [
      0.125,
      -0.375
    ],
    [
      -0.125,
      0.375
    ],
    [
      0.375,
      0.125
    ],
    [
      -0.375,
      -0.125
    ]
  ],
  "host": {
    "owns": [
      "layer.hand"
    ]
  }
}
```

Owning the layer means the pack must arrange for it to be visible. The game can still render the model with its usual shader. We will request its finished color, then decide when to composite it. You do not need to write an extra vertex program for this approach.

## 2. Reserve the foreground

Open `kavora/resources.json`. Make three changes in this order.

1. Add `hand` to `imports` at binding 24. A frame without a hand draw, for example in a different camera mode, can now receive a 1 × 1 zero texture. We will use normalized UV coordinates for a safe lookup.
2. Append another `rgba8` image to `images` at binding 25. Give it the full display width and height with no history.
3. In `presentation` keep the color and resolve from lesson 9. Add `foreground` at the same level and point it at 25.

This is the complete `kavora/resources.json` after all three changes.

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
    },
    "presentHdr": {
      "source": "present.hdr",
      "binding": 20
    },
    "presentMotion": {
      "source": "present.motion",
      "binding": 21
    },
    "presentDepth": {
      "source": "present.depth",
      "binding": 22
    },
    "presentReactive": {
      "source": "present.reactive",
      "binding": 23
    },
    "hand": {
      "source": "hand.color",
      "binding": 24,
      "missing": "zero"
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
    },
    {
      "binding": 15,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 16
    },
    {
      "binding": 17,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 18,
      "previous": 19,
      "samplePrevious": true,
      "valid": "published",
      "publish": "resolve"
    },
    {
      "binding": 25,
      "format": "rgba8",
      "size": [
        "outW",
        "outH"
      ],
      "usage": [
        "storage"
      ]
    }
  ],
  "presentation": {
    "color": 8,
    "resolve": {
      "pass": "resolve",
      "target": 17
    },
    "foreground": 25
  }
}
```

## 3. Make a place for the draw

In `kavora/passes.json` find the two operations named `resolve` and `present`. Insert this object between them. Keep the comma after `resolve` and add another after the new object.

```json
{
  "scene": "hand"
}
```

We already left the main scene declaration in `kavora/scene.json` when we added water. The new marker tells Minecraft when to make the hand available. The earlier `resolve` pass still sees only the world.

## 4. Send the hand to the loader

Open `kavora/programs/grade.glsl` and add these two declarations at the end of the file, outside the functions.

```glsl
layout(binding=KV_BIND_HAND) uniform sampler2D handLayer;
layout(binding=25, rgba8) uniform writeonly image2D foreground;
```

Open `kavora/programs/present.comp`. The `#ifdef KV_BIND_HAND` branch was already waiting here. The new import supplies that macro. The final two stores now write different images.

```glsl
imageStore(display, p, vec4(encode(c), 1.0));
vec4 hand = textureLod(handLayer, uv, 0.0);
imageStore(foreground, p, clamp(hand, 0.0, 1.0));
```

The hand texture already includes coverage. Imagine an edge pixel covering half of a red sleeve. Its stored red is 0.5 and its alpha is 0.5. Multiplying the red by alpha again would turn it into 0.25, leaving a dark outline. Pass premultiplied color on unchanged.

## 5. Verify the boundary

Reload. Try the spyglass again. Switch to third person. The arm should disappear without leaving a silhouette in the world. Return to first person and turn quickly. If you see two hands, check whether one copy was blended into `display` and another written to `foreground`. If the water shows through a solid palm, inspect hand alpha before changing any temporal settings.

The example deliberately puts the hand outside the world color treatment. A pack that wants atmospheric fog or bloom on a model would need to shade that layer before this final write. Keep the different hand projection in mind.

## 6. Make an installable copy

1. Save the working folder. Open `shaderpacks/Afterglow/` in your file manager. You should see `kavora/` directly inside.
2. Select **the `kavora` folder** and create a ZIP with your operating system's compression command. Name it `Afterglow.zip`.
3. Open the ZIP and verify that `kavora/pack.json` is immediately inside it. A path beginning `Afterglow/kavora/` has one directory too many.
4. Move the ZIP to a separate test profile's `shaderpacks/` folder. Keep the original folder in your development profile. Open the test profile and select the pack with **I**.
5. Try the same view at a different window size and with no saved settings. Check rain, cutout leaves, a moving model and the off hand.

[Download the finished Afterglow pack](../downloads/afterglow-10.zip). The [source tree](../../../examples/course/kavora/) has the same files.

## Where to go next

The near window, simple shadow projection and camera-only motion are deliberate simplifications. A useful next experiment is to stop wetting the inside of a building. Start with [gradual wetness](../how-to/wetness.md), then [restrict rain to upward-facing surfaces](../how-to/exposed-ground.md). You now have all the ingredients to compare a post-process estimate with a value captured during a game draw.
