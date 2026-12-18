# 4. Bloom and exposure

Look at the edge of the sun. If a pixel is already white, adding more light to that pixel won't make it look any brighter on your monitor. It *can* brighten a neighboring pixel. That spill of light is the effect we'll use to suggest an intense source.

![Lesson 3. The shafts are visible, but the edge of the sun is still hard.](../images/shore-3.png)

![Lesson 4. The brightest areas spread a little into their surroundings.](../images/shore-4.png)

## Find the highlights

Start with [lesson 3](../downloads/afterglow-3.zip). Open `Afterglow/kavora/programs/scatter.comp` and find the loop that runs four times. In the previous lesson we only needed the fourth channel. The other three now hold the colors of bright parts of the picture. Read this line from the inside out.

```glsl
glow += c * smoothstep(0.34, 1.4, luma(c)) * 0.25;
```

`luma` is the weighted sum you used for grayscale. A dark pixel contributes nothing. One above 1.4 contributes its full color, and the transition in between is gradual. Four samples each contribute a quarter. Sampling a small area helps a bright leaf tip stay visible when the camera moves just enough to put it between the centers of two low-resolution pixels.

To see which pixels qualify, replace the last store in `finish.comp` with this one and reload.

```glsl
imageStore(display, p, vec4(encode(textureLod(light, uv, 0.0).rgb), 1.0));
```

Expect a mostly dark picture with patches of sky. If the grass is glowing too, raise the lower threshold. If the sun is missing, check that `aerial` writes linear light to `rgba16f`. An eight-bit normalized intermediate would have cut off everything above one. Restore the original store.

## Spread the light

Look at `glowAt` in `finish.comp`. The two loops cover offsets from −3 to 3 on each axis, a square of 49 samples. Dividing by the dimensions of the small image converts a one-pixel offset into a UV offset. Near the center, the weights are large. Farther out, they fall quickly.

```glsl
vec2 o = vec2(x, y);
float weight = exp(-0.31 * dot(o, o));
sum += textureLod(light, uv + o * texel, 0.0).rgb * weight;
total += weight;
```

Why divide the sum by `total`? Imagine every sample were the same gray. Blurring a uniform gray patch should produce exactly the original gray. Try changing 0.31 to 0.12. The halo should grow wider without the whole sky suddenly getting brighter. This small filter favors readability. A larger production filter can split the two axes into separate passes.

## Fit bright light onto the display

Open `kavora/options.json`. The new controls have three different jobs. **Bloom** scales the light arriving from neighboring pixels. **Exposure** scales the whole image. **Color grade** mixes the unprocessed color with a curve that rolls off bright whites. The **Lesson** control lets you compare the result with the earlier stages from the exact same viewpoint.

Save this complete menu. The `enabled` expressions decide which controls are available while an earlier lesson is selected.

```json
{
  "options": [
    {
      "key": "lesson",
      "choices": [
        1,
        2,
        3,
        4
      ],
      "initial": 4,
      "labels": [
        "ag.original",
        "ag.air",
        "ag.rays",
        "ag.final"
      ]
    },
    {
      "key": "mist",
      "unit": "PCT",
      "min": 0,
      "max": 150,
      "step": 5,
      "initial": 75,
      "enabled": "lesson>=2"
    },
    {
      "key": "shafts",
      "unit": "PCT",
      "min": 0,
      "max": 150,
      "step": 5,
      "initial": 90,
      "enabled": "lesson>=3"
    },
    {
      "key": "bloom",
      "unit": "PCT",
      "min": 0,
      "max": 150,
      "step": 5,
      "initial": 55,
      "enabled": "lesson>=4"
    },
    {
      "key": "exposure",
      "unit": "EV",
      "min": -20,
      "max": 20,
      "step": 1,
      "initial": 1,
      "enabled": "lesson>=4"
    },
    {
      "key": "grade",
      "unit": "PCT",
      "min": 0,
      "max": 100,
      "step": 5,
      "initial": 80,
      "enabled": "lesson>=4"
    }
  ]
}
```

Open `kavora/frame.json` and replace it with this version. Look for the four values in positions 7 through 10. Those slots are already named `bloom`, `exposure`, `grade` and `lesson` in `kavora/programs/common.glsl`.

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
    "lesson",
    "0",
    "0"
  ]
}
```

The English labels from lesson 3 already cover these keys. Reload and choose **Finished**. In `kavora/programs/finish.comp` the condition `lesson >= 4.` now succeeds. The shader adds the blurred light and passes the result to `film`.

```glsl
vec3 x = c * exposure * 0.84;
vec3 mapped = clamp((x * (2.51*x + 0.03)) /
                    (x * (2.43*x + 0.59) + 0.14), 0.0, 1.0);
```

This curve compresses highlights so two different bright clouds can remain distinguishable. `exposure` scales the light **before** that compression. The value 0.84 is an artistic choice for this scene. Try replacing `mapped` with `clamp(x,0.0,1.0)` and moving the exposure slider upwards. The sky quickly turns into a single white shape. Restore the curve.

`film` also cools the dark tones and warms the highlights. Keep the grade at 100% when you want to see the full curve. Set it to zero to see the untreated linear color with display encoding. The curve and tint share one control in this pack.

## Follow one slider from the menu to the GPU

Open the definition of **Exposure**. It stores an integer in tenths of a stop. `initial: 1` means +0.1 EV. The frame expression `pow(2,exposure/10)` turns that integer into a multiplier. Setting it to 10 doubles the light and −10 halves it. The GLSL variable occupies the eighth scalar in the settings block. Its position is what connects it to the expression.

For a small project of your own, add a **Warmth** slider. Use the first spare slot after `lesson` in `frame.json` for `warmth/100`. Rename `pad0` to `warmth` in `common.glsl`. In `film`, replace the use of `split` in the multiplication with `mix(vec3(1.0),split,warmth)`. A range of 0 to 100 in steps of 5 works well. Add the display name under `kv.option.warmth` in `lang/en_us.json`.

Turn **Warmth** to zero. The halo should survive and the amber tint should recede. If the halo disappears too, check the parameter order. Keep your variation in a separate folder so the [terrain lesson](05-water.md) can use the original settings layout.

[Download the completed lesson](../downloads/afterglow-4.zip).
