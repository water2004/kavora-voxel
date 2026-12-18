# 9. Find the same point in the previous frame

Look at a thin branch against a bright sky. Shift the camera slowly. When the branch covers less than a pixel, a small movement can make the sample land first on the branch and then on the sky. We can spread the samples over several frames. We also need a way to stop yesterday's sky leaking through today's branch.

Begin with [lesson 8](../downloads/afterglow-8.zip) at native resolution. This lesson adds a temporal resolve. A **resolve** produces a new picture from the current sample and any older samples we decide to keep.

## 1. Move the sample, not the world

Open `Afterglow/kavora/pack.json` and add `jitter` after `modelTextures`. Each pair offsets the projection by a fraction of a render pixel. Here is the complete manifest with a four-frame sequence.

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
  ]
}
```

Think of the four offsets as four points inside one square. A fine edge is likely to cross some of them. If the final pixel uses only the newest point, it will shake. We have to find the old sample of the same part of the world before combining them. Delay the reload until step 6.

## 2. Make a place to store linear color

Open `kavora/resources.json`. Keep the existing images. Append the two records with primary bindings 15 and 17 in the complete file.

| Binding | Value in this lesson |
| --- | --- |
| 15 | Current linear color, written after the air and shaft calculations |
| 16 | Sampler for that same color |
| 17 | Newly reconstructed HDR and depth |
| 18 | Sampled view of the new result |
| 19 | Sampled view of the previous published result |

Here is the complete `kavora/resources.json` for lesson 9. It includes the four presentation imports and resolve target that we will connect in step 6. Wait to reload until all their writers exist.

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
    }
  ],
  "presentation": {
    "color": 8,
    "resolve": {
      "pass": "resolve",
      "target": 17
    }
  }
}
```

In `kavora/programs/` create `combine.comp` from the file list. It takes the shaft addition out of `finish.comp`, reads the atmosphere at 5 and the scatter texture at 7, then writes the combined light to 15. We will apply bloom, exposure and the display curve **after** reconstruction. Changing exposure should not alter the meaning of an old sample.

## 3. Project one point into last frame

Create `kavora/programs/velocity.glsl`. Use the complete file from this lesson. It declares `sourceHDR` at 16 and defines a function called `motion`. Look at these lines in that function.

```glsl
vec4 q = inverseVP * vec4(uv * 2.0 - 1.0, z, 1.0);
vec4 prev = previousVP * vec4(q.xyz + viewDelta * q.w, q.w);
vec2 old = prev.xy / max(prev.w, 1e-6) * 0.5 + 0.5;
```

The first line undoes this frame's projection. The second shifts the point into the previous eye's coordinate system and projects it again. The third turns the result into a texture coordinate. Keeping the fourth coordinate until the division also lets a direction at infinity ignore translational motion.

If `old.x` is 0.6 and `uv.x` is 0.5 in a 1000-pixel view, this feature used to be 100 pixels farther right. Its horizontal displacement is positive 100. The function adds the difference in sample offsets to remove artificial jitter from the exported velocity.

## 4. Decide when history exists

In `kavora/frame.json`, replace the third value in the last group of four `parameters`. Count from the beginning if your editor shows the whole array on one line. This is the fifteenth value, sent to `reuse` in `common.glsl`.

```text
published && !fresh && hasPrevious && !mediumChanged && travel<1 && changedSections==0
```

`published` is the name in the image record for binding 17. It tells us the history image has received a successful write. `hasPrevious` tells us a previous camera exists. We need both. The remaining terms are conservative choices for this lesson. A single changed section resets the whole picture here. A more selective filter can invalidate only its affected pixels.

Verify the location of the expression in the full `kavora/frame.json` before continuing.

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
    "published && !fresh && hasPrevious && !mediumChanged && travel<1 && changedSections==0",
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

Create `kavora/programs/resolve.comp` from the complete source. The earlier frame used a jittered image grid. To sample that image, the shader puts the offset back.

```glsl
vec2 sampleDelta = speed + jitterPixels.xy - jitterPixels.zw;
vec2 oldUv = (vec2(p) + 0.5 + sampleDelta) / vec2(viewSize);
```

## 5. Reject the wrong surface

Inside `resolve.comp` the loader supplies the previous image at binding 19. The program saved window depth in alpha. At a newly exposed edge the old depth often belongs to the object that just moved away. Reject mismatches and coordinates beyond the image.

The nested loop around the current pixel finds the smallest and largest color in a 3 × 3 neighborhood. Clamping history to that range prevents an old bright sky sample from leaving a long white streak across a dark surface.

```glsl
float trust = abs(old.a - z) < max(0.00002, z * 0.025) ? 0.76 : 0.0;
c = mix(c, clamp(old.rgb, lo, hi), trust);
```

The comparison is a simple approximation. Depth changes with the camera, and an independently moving animal needs its own motion. This lesson reconstructs stationary world geometry. The numbers are choices for this example.

## 6. Connect the native and external paths

Back in `kavora/resources.json` add the four `present.*` imports from this lesson. In `presentation` keep `color` at 8 and add `resolve` with pass `resolve` and target 17. The loader can now replace that particular operation when an external provider is active.

Under `kavora/programs/` create these remaining files in order.

1. **`export.comp`** includes `velocity.glsl` and `api/temporal.glsl`. It sends unexposed color, reversed depth, displacement and reactivity through `kvStoreFrame`.
2. **`grade.glsl`** holds `glowAt` and `film` from the old finish program. It also declares the display image.
3. **`present.comp`** reads `kvResolved(uv)` and adds glow, exposure and the display curve. This helper handles output orientation. For a single output texel you can also pass an integer pixel coordinate to `kvResolved`. Leave the Y coordinate alone.

In `kavora/passes.json` keep every operation up to and including `scatter`. Replace the final `finish` entry with `combine`, `export`, `resolve` and `present` in that order. Compare the completed array in the file list. `export` needs `when` set to `exports` and `requires` set to an array containing `present.inputs`. Only `present` in this group uses the output size. Here is the full `kavora/passes.json`. In particular, look at the order of the last four operations and their work sizes.

```json
[
  {
    "name": "land",
    "defines": [],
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
  },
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
  },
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
    "name": "combine",
    "program": {
      "stages": {
        "compute": "combine.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  },
  {
    "name": "export",
    "program": {
      "stages": {
        "compute": "export.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ],
    "when": "exports",
    "requires": [
      "present.inputs"
    ]
  },
  {
    "name": "resolve",
    "program": {
      "stages": {
        "compute": "resolve.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  },
  {
    "name": "present",
    "program": {
      "stages": {
        "compute": "present.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

Save and reload. Once the new path works, retire `kavora/programs/finish.comp`.

## 7. Catch a sign error

Stand still and temporarily display the absolute value of velocity as red and green in `resolve.comp`. A stationary wall should stay dark through the jitter cycle. If it pulses at four-frame intervals, look at the order of `jitterPixels.xy` and `.zw`. Restore the resolve. Walk rapidly sideways past a fence and inspect the gaps. New background should appear promptly.

If an external provider is installed, switch to it and repeat the test. The scene should keep the same orientation. The native path remains usable on its own.

[Download lesson 9](../downloads/afterglow-9.zip) · [Finish with the hand layer](10-hands.md)
