# 23. Quality presets

The pack now has two ways to test fog shadows, three useful sources of reflected color and several independent histories. Suppose a player likes the wet street but wants to spend less time drawing mist. They should be able to change the grid without resetting their preferred exposure.

Continue in your editable pack, or extract [Afterglow 22](../downloads/afterglow-22.zip) and work inside `kavora/`. In this final lesson you'll build a menu and follow each choice into the graph. You'll also test a setting that reduces a draw to zero instances, a case that can leave a very convincing frozen rainstorm on screen.

![The completed pack with wet stone, colored reflections, fine precipitation and atmospheric light.](../images/rain-final.png)

## 1. Decide which choices belong together

Open `options.json`. Find `bloom`, `exposure` and `grade`. Add `"preserveHistory": true` to each. These controls affect final presentation in this pack. The values we accumulate for the world, exposure meter and reconstructed HDR keep the same meaning.

Now append three entries to the `options` array.

```json
[
  {
    "key": "detail",
    "choices": [
      8,
      12,
      16
    ],
    "initial": 8,
    "labels": [
      "ag.fine",
      "ag.medium",
      "ag.coarse"
    ],
    "enabled": "fogDensity > 0",
    "deferred": true
  },
  {
    "key": "reflections",
    "choices": [
      0,
      1,
      2
    ],
    "initial": 2,
    "labels": [
      "ag.sky",
      "ag.screen",
      "ag.hybrid"
    ]
  },
  {
    "key": "dropStrength",
    "unit": "PCT",
    "min": 0,
    "max": 150,
    "step": 5,
    "initial": 100
  }
]
```

Read their stored values before choosing labels. `detail` stores a width in render pixels. A width of 16 means fewer cells than a width of 8. `reflections` stores a method number. `dropStrength` stores a percentage, independent of whether the ground is wet. We defer applying `detail` because the grid allocation itself changes.

## 2. Give the controls a home

Add `presets` and `pages` as siblings of `options` in `options.json`. Close the existing options array with a comma before adding the two properties.

```json
{
  "presets": [
    {
      "name": "ag.fast",
      "values": {
        "detail": 16,
        "fogDensity": 60,
        "preciseFog": 0,
        "reflections": 0
      }
    },
    {
      "name": "ag.full",
      "values": {
        "detail": 8,
        "fogDensity": 95,
        "preciseFog": 1,
        "reflections": 2
      }
    }
  ],
  "pages": {
    "root": {
      "columns": 2,
      "items": [
        {
          "presets": true
        },
        {
          "page": "weather"
        },
        {
          "page": "camera"
        },
        {
          "option": "visualize"
        }
      ]
    },
    "weather": {
      "columns": 2,
      "items": [
        {
          "option": "mist"
        },
        {
          "option": "shafts"
        },
        {
          "option": "fogDensity"
        },
        {
          "option": "detail"
        },
        {
          "option": "preciseFog"
        },
        {
          "option": "reflections"
        },
        {
          "option": "dropStrength"
        }
      ]
    },
    "camera": {
      "columns": 2,
      "items": [
        {
          "option": "grade"
        },
        {
          "option": "bloom"
        },
        {
          "option": "exposure"
        },
        {
          "option": "adapt"
        }
      ]
    }
  }
}
```

Follow the menu from `root`. The weather page links the cost of a technique to its visual settings. The camera page keeps exposure, grade and bloom together. The diagnostic selector stays on the first page so you can compare settings without navigating through the whole tree.

A preset only assigns the keys listed in its `values`. Check the two lists. Neither one writes `exposure`, `grade`, `adapt` or `dropStrength`. A player who turned off visible streaks can switch presets without getting the streaks back.

Merge these labels into `lang/en_us.json`.

```json
{
  "ag.fast": "Light rain",
  "ag.full": "Storm glass",
  "ag.fine": "8 px",
  "ag.medium": "12 px",
  "ag.coarse": "16 px",
  "kv.page.weather": "Rain and atmosphere",
  "kv.page.camera": "Camera and color",
  "kv.preset.tip": "Set the rain fog and reflection method. Keep your camera controls.",
  "ag.sky": "Sky",
  "ag.screen": "Screen",
  "ag.hybrid": "Screen and blocks",
  "kv.option.reflections": "Puddle reflections",
  "kv.option.reflections.tip": "Select a sky estimate, a screen trace, or a screen trace with world intersections.",
  "kv.option.detail": "Fog cell width",
  "kv.option.detail.tip": "Size of a fog cell in render pixels. Smaller cells keep more detail.",
  "kv.option.dropStrength": "Rain streaks",
  "kv.option.dropStrength.tip": "Adjust falling rain and snow without changing ground wetness."
}
```

The downloadable pack also contains `lang/zh_cn.json` as an example of a second locale. To add a translation, use the same keys in a file named for that locale. Keep the keys in the graph unchanged.

## 3. Resize the allocation and the work together

Open `resources.json`. Edit the two entries with primary bindings 52 and 54 in place. Replace their fixed tile widths with `detail`.

```json
{
  "images": [
    {
      "binding": 52,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 53,
      "size": [
        "w/detail",
        "h/detail",
        "32"
      ]
    },
    {
      "binding": 54,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 55,
      "size": [
        "w/detail",
        "h/detail",
        "32"
      ]
    }
  ]
}
```

In `passes.json` replace only the `work` arrays for the following three operations. This excerpt shows their complete entries so you can check the ray variant too.

```json
[
  {
    "name": "injectRays",
    "program": {
      "stages": {
        "compute": "inject.comp"
      }
    },
    "work": [
      "w/(detail*8)",
      "h/(detail*8)",
      "32"
    ],
    "when": "useVolume && rays",
    "requires": [
      "vulkan.rayQuery"
    ],
    "extensions": [
      "GL_EXT_ray_query",
      "GL_EXT_buffer_reference2"
    ],
    "defines": [
      "QUERY_SHADOWS"
    ]
  },
  {
    "name": "inject",
    "program": {
      "stages": {
        "compute": "inject.comp"
      }
    },
    "work": [
      "w/(detail*8)",
      "h/(detail*8)",
      "32"
    ],
    "when": "useVolume && !rays"
  },
  {
    "name": "integrate",
    "program": {
      "stages": {
        "compute": "integrate.comp"
      }
    },
    "work": [
      "w/(detail*8)",
      "h/(detail*8)"
    ],
    "when": "useVolume"
  }
]
```

Changing the allocation alone would still dispatch the old number of groups. Changing only the dispatch could leave part of the old grid unwritten. At 1280 pixels wide and a tile width of 12, the last tile covers a fraction of the full width. The dispatch must cover 107 cells, which requires 14 groups of eight. The bounds checks in the two shaders protect the final group.

Try 8 and 16 at the same resolution. Doubling the width roughly quarters the number of cells in a slice. It leaves the slice count and the full-screen composition work unchanged. You cannot infer the change in total frame time from this ratio.

## 4. Connect the two remaining choices to GLSL

In `frame.json` replace the last four entries in `parameters` with the following.

```json
[
  "fogDensity/100",
  "useVolume",
  "reflections",
  "dropStrength/100"
]
```

Replace `vec4 fogSettings;` at the end of `Settings` in `common.glsl` with these four scalars. They occupy the same aligned group.

```glsl
    float fogScale, fogActive, reflectionMode, streakScale;
```

Make these substitutions before reloading. Search for `fogSettings` afterwards. The earlier name should have no uses left.

| File | Find | Replace with |
| --- | --- | --- |
| `inject.comp` | `fogSettings.x` | `fogScale` |
| `aerial.comp` | `fogSettings.x` | `fogScale` |
| `aerial.comp` | `fogSettings.y` | `fogActive` |
| `inspect.comp` | `fogSettings.y` | `fogActive` |

## 5. Skip the reflection work nobody will read

In `passes.json` add the `when` condition to `palette`. Keep its change tracking.

```json
{
  "name": "palette",
  "program": {
    "stages": {
      "compute": "palette.comp"
    }
  },
  "work": [
    "stateCount/64"
  ],
  "changes": [
    "worldGeneration",
    "stateCount"
  ],
  "when": "reflections == 2"
}
```

In `light.comp` find the code just below `vec3 start = relative + …`. Replace the section from the declaration of `screen` to the end of the reflection mix.

```glsl
                vec4 screen = vec4(0.0);
                if (reflectionMode >= 1.0) screen = screenHit(start, r);
                vec3 fallback = skyReflection(r);
                if (reflectionMode >= 2.0 && screen.a < 1.0 && r.y > 0.0)
                    fallback = worldReflection(viewEye + start, r, fallback);
                vec3 reflection = mix(fallback, screen.rgb, screen.a);
                c = encode(mix(linearize(c), reflection, film.y * fresnel));
```

Follow each selection through the two branches. **Sky** never calls either trace. **Screen** calls `screenHit` and uses the sky on a miss. **Screen and blocks** can call `worldReflection`, which is the only reader of our palette. The palette buffer is still declared. We saved work on the other paths without changing the buffer layout.

## 6. Stop drawing drops without freezing the layer

In `seeds.comp` multiply the existing opacity by `streakScale`. This is the complete new line.

```glsl
        float opacity = streakScale * weatherIntensity * fade * (snow ? 0.65 : 0.24);
```

In `passes.json` update `seeds` as shown and change the `work` array at the end of `fall`. Keep its graphics state, especially the clear on binding 51.

```json
{
  "name": "seeds",
  "program": {
    "stages": {
      "compute": "seeds.comp"
    }
  },
  "work": [
    "weatherColumns/64"
  ],
  "when": "dropStrength > 0"
}
```

```json
{
  "work": [
    "4",
    "dropStrength ? weatherColumns*8 : 0"
  ]
}
```

At zero strength there is nothing to generate. The draw requests zero instances, but its attachment still needs to start transparent. Skipping the entire operation with a condition would also skip that clear. In lesson 13 we solved a similar problem by skipping the reader. Here `combine` always samples the weather layer, so clearing the target is the useful behavior.

## 7. Test the finished pack as a player

Apply **Storm glass** and set a distinctive manual exposure. Use the **Inspect the frame** selector from lesson 20 as you run these checks.

| Change one thing | What to check | Where to look if it fails |
| --- | --- | --- |
| Switch to **Light rain** | Manual exposure stays put. The puddles keep the sky but lose the traced wall. | The preset keys and the two reflection branches |
| Set **Rain streaks** to zero during rain | Drop coverage goes dark. Wet paving and the game's separate splashes may remain. | The instance count and clear operation on 51 |
| Choose **12 px**, then resize the game window | Fog reaches the last row and column. | Image sizes and all three work expressions |
| Disable **Trace fog shadows** | Fog still appears in the rain. | The `!rays` writer, followed by `integrate` |
| Return to **Final image** and walk under the roof | Ripples stop under cover. Water already there can dry gradually. | The current column and the saved state in lesson 16 |
| Try native and loader reconstruction | The inspector is off, the hand is sharp and a temporary mask is absent. | `export`, `resolve` and the foreground path |

When everything works, return the inspector to **Final image** and package your own copy as in [lesson 10](10-hands.md). Check it in a clean profile before distributing it. The [complete source tree](../../../examples/after-the-rain/kavora/) matches the final checkpoint.

## Where the next experiments start

You can now change the structure of the frame as well as the shader math. Pick one limitation you can show in a repeatable view.

- **Flat color in a distant reflection.** Keep the confidence calculation from [lesson 14](14-reflections.md). Replace the palette lookup in [lesson 15](15-tracing.md) with a textured hit. Start with [terrain mesh access](../reference/world/meshes.md).
- **A large wetness update on a quiet day.** Measure the full window in [lesson 16](16-reservoir.md). Track which sections still have water before skipping any updates. Make sure untouched cells survive publication of a new history image.
- **Light shafts that leak at the window edge.** Display the coverage of [lesson 19](19-queries.md) with the [split view](20-inspector.md). Compare the ray origin, the actual loaded sections and the length of the shadow ray.

[Settings reference](../reference/pack/settings.md) · [Choose another technique](../how-to/tasks.md) · [Port an Iris effect](../porting/iris-example.md)

[Download Afterglow 23](../downloads/afterglow-23.zip) · [Course map](getting-started.md)
