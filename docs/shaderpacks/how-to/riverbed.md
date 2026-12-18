# Let water see the lit riverbed

A water shader needs to read the land under a river while Minecraft is drawing the water itself. At this point a screenshot of the final frame is too late. We can run a lighting pass after the land and before the water, then give its output to the water shader.

[Download Layer Study](../downloads/layers.zip) or [open its source](../../../examples/shaderpacks/layers/kavora/). The paths below start in its `kavora/` folder.

## 1. Give the terrain an extra output

In `scene.json`, the opaque program lists `skyLight` as its first extra target. In `programs/terrain.fsh`, write the current surface light to location 1, while location 0 still writes the regular color. Keep the alpha cutoff ahead of both writes. A leaf hole must remain a hole in both targets.

```glsl
layout(location=0) out vec4 color;
layout(location=1) out float skyLight;
```

Import the [attachment](../reference/buffers/attachments.md) as `attachment.skyLight` in `resources.json`. In this example `hasLight` is sent to the pass as a push constant so a missing draw cannot cause a screen-size fetch on a 1 × 1 texture.

## 2. Make a lit image

In the same resource file create a read view and a write view of one image.

```json
{
  "binding": 4,
  "format": "rgba16f",
  "usage": [
    "storage",
    "sampled"
  ],
  "sampled": 5
}
```

`programs/light.comp` reads `view.color` while the main target still contains opaque geometry. It multiplies the terrain color by a tint derived from the light value, then writes the result at 4. Swap the tint for pure red to test the next step.

## 3. Resume the scene

In `passes.json` keep these two entries next to each other.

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
        "value": "hasLight"
      }
    ]
  },
  {
    "scene": "translucent"
  }
]
```

The marker yields control to the game. In `scene.json` locate `programs.translucent` and add the sampler to that object.

```json
{
  "samplers": {
    "litBase": {
      "binding": 5,
      "after": "light"
    }
  }
}
```

`after` names the **producer**, while `binding` identifies its sampled image. The game binds it to the corresponding uniform name.

```glsl
#ifdef TRANSPARENT
uniform sampler2D litBase;
#endif
```

In the translucent branch of `main` the same pixel is now addressable in the background.

```glsl
vec2 pixel = gl_FragCoord.xy / vec2(textureSize(litBase, 0));
vec3 transmitted = texture(litBase, pixel).rgb;
color = vec4(mix(transmitted, lit, 0.7), texel.a);
```

Reload. Only the translucent mix should acquire the red test color. If the whole scene changes, check which pass you edited. If the result is black, check that the sampler uses 5 and the producer ran. Restore the tint. Layer Study applies this to the whole translucent stage. [Lesson 5](../tutorial/05-water.md) uses a surface tag to confine it to water.
