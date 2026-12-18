# 5. Let the riverbed show through the water

Find a shallow river. Look at a stone on the bank and then at a similar stone underwater. We want both stones to receive the same evening light, but only the submerged stone should be tinted by the water. At the end of lesson 4 the two colors have already been mixed. We need to catch the riverbed **before** the water covers it.

![A shallow-water test with the lit ground visible through the surface.](../images/water.png)

Start from [lesson 4](../downloads/afterglow-4.zip). Keep `Afterglow/` open in your editor. This time several files refer to each other. Save them as you go and wait until step 6 to reload. Use [the finished lesson](../downloads/afterglow-5.zip) to check the complete files.

## 1. Mark the faces that are water

Inside `Afterglow/kavora/` create `surfaces.json` next to `resources.json`. Paste this entire object.

```json
{
  "blocks": [
    {
      "select": [
        "water"
      ],
      "value": 1
    },
    {
      "select": [
        "@leaves"
      ],
      "value": 2
    }
  ]
}
```

We chose the numbers 1 and 2. They only mean water and leaves within our pack. The loader puts a short tag on each matching terrain face. Glass and water can both be translucent, so testing the draw stage alone would also turn windows blue.

## 2. Ask for two terrain programs

Create `kavora/scene.json`. Paste the following. This is the new scene declaration. We will point the loader to it in a moment.

```json
{
  "surfaces": "surfaces.json",
  "attachments": {
    "surface": {
      "format": "rgba8"
    }
  },
  "programs": {
    "opaque": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "targets": [
        "surface"
      ]
    },
    "translucent": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "samplers": {
        "litGround": {
          "binding": 10,
          "after": "light"
        }
      }
    }
  }
}
```

Open `kavora/pack.json`. Add the scene path after the graph path. Compare the complete file below with yours.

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
  "scene": "scene.json"
}
```

Both draws use the same source files. The game compiles a separate variant for translucent terrain. On opaque draws we save four extra numbers in `surface`. On translucent draws we read a texture called `litGround`. We will produce that texture in step 5.

## 3. Follow one vertex into a fragment

In `kavora/programs/` create `terrain.vsh`. Open its complete source in the file list above and copy it into the empty file. Keep the `#version` and Sodium includes. Unlike the compute programs, this shader joins a game draw. It needs the same vertex decoding and camera transform as the rest of the terrain.

Find the last three lines in `main`. They pass the tint, two light levels and a packed integer to the fragment program. In particular, `flags = _material_params` preserves the surface tag. The vertex declaration says `flat` because an integer label must stay constant across the face.

In that same folder create `terrain.fsh` and copy this lesson's file. Find these two lines in `main`, separated by the lighting calculation.

```glsl
uint tag = (flags >> 3u) & 31u;
// In the opaque branch
surface = vec4(lightLevel, float(tag) / 31.0, 1.0);
```

The game uses the low three bits. Shifting right by three gives us the five tag bits. Storing a tag directly in normalized color would clamp every value above one. Dividing by 31 preserves all 32 choices. Our red channel is block light, green is sky light, blue is the tag, and alpha tells us a surface wrote the pixel. Keep the cutout discard above this write or holes between leaves will acquire false surfaces.

## 4. Give the two stages their parameters

Open `kavora/frame.json`. This lesson introduces another parameter array, `sceneParameters`. The terrain program runs before the graph can know which surfaces were captured. It needs the four early values in that new array. The last group of the existing `parameters` array sends capture results to the later compute program.

Replace the file with the following.

```json
{
  "queries": {
    "medium": "camera.medium"
  },
  "parameters": [
    "-sin(sunAngle)",
    "cos(sunAngle)",
    "rain",
    "daylight && !medium",
    "mist/100",
    "shafts/100",
    "bloom/100",
    "pow(2,exposure/10)",
    "grade/100",
    "4",
    "0",
    "0",
    "hasOpaque",
    "mobile",
    "0",
    "0"
  ],
  "sceneParameters": [
    "wallSeconds",
    "rain",
    "daylight?max(.03,cos(sunAngle)*.76+.24):.33",
    "0"
  ]
}
```

Return to `terrain.fsh`. The named block `SceneParameters` receives those values as `climate`. `climate.z` dims the sky light after sunset. The game binds this block by name. In `kavora/programs/common.glsl`, extend the compute `Settings` block after `pad1` with `float solidValid, useMoving, reuse, pad2;`. This matches the last four late parameters.

Use this lesson's `kavora/options.json` to remove the comparison switch. From now on the finished color treatment is always active, so the lesson slot in `frame.json` contains `"4"`.

## 5. Light the ground before drawing water

Open `kavora/resources.json`. Add `surface` and `before` under `imports`. One reads what we wrote to the extra target, the other keeps the opaque color before the game draws water. When either capture is missing, the corresponding validity flag is zero.

In the same file add an image to `images` with storage binding 9 and sampled binding 10. This is the complete version after both edits.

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

Create `kavora/programs/light.comp` and `kavora/programs/sun.glsl` from the file list. The latter is a projection helper for lesson 7. For now focus on the unguarded lines in `light.comp`. The pass reads the green channel, then shifts the surface color from a cool tint towards warm sunlight. The output at 9 is the entire lit background.

Open `kavora/passes.json` and insert two entries before `aerial`. The first schedules the new compute program. The second tells the game to draw water now. Compare the position of this marker with the compute program that reads the finished scene in step 6. Here is the completed file.

```json
[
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
    ]
  },
  {
    "scene": "translucent"
  },
  {
    "name": "aerial",
    "program": {
      "stages": {
        "compute": "aerial.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  },
  {
    "name": "scatter",
    "program": {
      "stages": {
        "compute": "scatter.comp"
      }
    },
    "work": [
      "w/32",
      "h/32"
    ]
  },
  {
    "name": "finish",
    "program": {
      "stages": {
        "compute": "finish.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

When `light` finishes, the translucent marker hands the draw back to Minecraft. The name `litGround` in `scene.json` connects binding 10 to `uniform sampler2D litGround;` in `terrain.fsh`. Only the `tag == 1u` branch mixes that background into the water.

## 6. Preserve the water in the next pass

Replace `kavora/programs/aerial.comp` with this lesson's version. Read its first conditional. When the main pixel is unchanged since the opaque snapshot, it uses the new lit ground. When the pixel changed, it keeps the later water or glass. This comparison is a teaching shortcut. Two layers can produce identical colors. A dedicated coverage attachment avoids that ambiguity.

Save all files and press **R**. The riverbed should now be cooler than the bank. Face a stained-glass window. If it turned blue too, look at the tag test. If the water is missing entirely, check whether `aerial.comp` unconditionally replaced the later picture.

## Inspect the hidden surface

To see the extra target, temporarily replace the last store in `light.comp` with these lines inside `main`. Test the capture flag before using screen coordinates.

```glsl
vec4 preview = pc.capturedSurface != 0
    ? texelFetch(surfaceData, p, 0)
    : vec4(0.0);
imageStore(litGround, p, vec4(preview.rgb, 1.0));
```

 Opaque green now measures exposure to the sky.

![The terrain attachment viewed as color. Its channels describe the surface before the water draw.](../images/surface.png)

Restore `light.comp`. In [lesson 6](06-lights.md) we will find out which block was under the cursor and bring a torch into the scene.
