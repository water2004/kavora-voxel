# Color and foreground

**Location**  `resources.presentation`\
**Required**  One final image at `color`. Add `foreground` when you want a separate first-person layer.

```json
{
  "images": [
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
      "binding": 25,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    }
  ],
  "presentation": {
    "color": 8,
    "foreground": 25
  }
}
```

Both bindings refer to different unconditional 2D storage images at **display** resolution. Do not attach history to either image. A pass must write all pixels, including transparent pixels of the foreground. With `r32ui` instead of `rgba8` use a `uimage2D` and `packUnorm4x8`.

## Write the two images

```glsl
layout(binding=8,rgba8) uniform writeonly image2D display;
layout(binding=25,rgba8) uniform writeonly image2D foreground;
layout(binding=KV_BIND_HAND) uniform sampler2D handLayer;

void presentPixel(ivec2 pixel, vec3 displayRGB) {
    vec2 uv = (vec2(pixel) + 0.5) / vec2(imageSize(display));
    vec4 hand = textureLod(handLayer, uv, 0.0);
    imageStore(display, pixel, vec4(displayRGB, 1.0));
    imageStore(foreground, pixel, clamp(hand, 0.0, 1.0));
}
```

Here `hand` is an import of `hand.color`. The pack owns `layer.hand`, declares a scene and schedules the `hand` scene marker before this pass. See [the complete graph](../../../../examples/course/kavora/passes.json). If you only want the game to draw its default hand, omit these declarations and the extra image.

## Composite once

A premultiplied foreground stores RGB already scaled by coverage. For a half-covered red edge over green, `foreground = (0.5,0,0,0.5)` and `background = (0,1,0)`. The result should be `(0.5,0.5,0)`. Use `foreground.rgb + background * (1.0 - foreground.a)` if you composite yourself. Multiplying the foreground by alpha again halves the red contribution.

The world image should be ready to display, with exposure and color encoding already applied. Keep HUD drawing with the loader. Provide [temporal inputs](reconstruction.md) before display effects if you want frame generation or an external upscaler.
