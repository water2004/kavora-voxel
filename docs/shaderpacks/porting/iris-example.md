# Port a two-pass Iris effect

[Download Rain Study](../downloads/rain-study.zip). Open the ZIP. It contains two folders at the root, `shaders/` and `kavora/`. Both describe the same small effect. Reading them side by side shows which parts of the effect depend on the rendering interface.

## Read the final shader first

[shaders/final.fsh](../../../examples/shaderpacks/rain-study/shaders/final.fsh) reads `colortex0` and darkens the edges. The most recent writer is [composite.fsh](../../../examples/shaderpacks/rain-study/shaders/composite.fsh). That program reads the **earlier** `colortex0`, tests depth, applies a tint only to geometry and writes the next version of the color.

Draw two arrows on paper. The first connects Minecraft's color to the tint pass. The second connects the tinted color to the vignette. They need different sources even though the original sampler has the same name.

## Assign images

Open [kavora/resources.json](../../../examples/shaderpacks/rain-study/kavora/resources.json).

| Value | Writer | GLSL read |
| --- | --- | --- |
| Game color | Loader | `KV_BIND_BASE`, binding 0 |
| Window depth | Loader | `KV_BIND_DEPTH`, binding 1 |
| Intensity and rain | Frame parameters | `KV_BIND_CONTROLS`, binding 2 |
| Tinted picture | Composite through storage 3 | Final through sampler 4 |
| Display | Final through storage 5 | Presented by the loader |

The intermediate is RGBA8. A high-precision replacement could change the quantization seen by the next pass. Preserve the original precision when the distinction matters. Both passes process independent pixels and can run as compute programs.

## Preserve the sky test

The original test expects the far plane at one. Look at [the corresponding compute shader](../../../examples/shaderpacks/rain-study/kavora/programs/composite.comp). Reversed game depth puts the sky at zero.

```glsl
bool sky = textureLod(depth, uv, 0.0).r <= 0.0;
```

This translation is specific to the game depth source. A custom shadow projection can have a different convention.

## Keep the color function

[The ported function](../../../examples/shaderpacks/rain-study/kavora/programs/lib/grade.glsl) mixes a clear-weather tint with a rainy tint. The original option becomes a function argument. [options.json](../../../examples/shaderpacks/rain-study/kavora/options.json) retains the four intensities 0, 30, 60 and 100. [frame.json](../../../examples/shaderpacks/rain-study/kavora/frame.json) sends intensity and rain in the first two float slots.

For a mid-gray surface with RGB (0.5, 0.5, 0.5), full rain and intensity 60, the tint is (0.8, 0.96, 1.1). The function produces (0.44, 0.488, 0.53) before the RGBA8 store. A sky pixel keeps its original color. Both go through the vignette.

## Check the final draw

[passes.json](../../../examples/shaderpacks/rain-study/kavora/passes.json) runs `composite` over the render size, then `final` over the display size. The pack owns `overlay.vignette`, so the game does not darken the corners a second time.

Set intensity to zero. The picture should still have darker corners. Raise it to 100 during rain and compare gray stone with open sky. This tests the division of work between the two programs. Use [the porting checklist](iris.md) when more writers, histories or dimensions are involved.
