# Plan the images for a pass chain

A useful resource list says what a pixel means, who writes it and how long it survives. Start with the smallest picture the consumer needs.

## A bloom example

| Number | Contents | Writer | Reader |
| --- | --- | --- | --- |
| 0 | Original game color | Game | Atmosphere |
| 4 and 5 | Linear atmosphere, full render size | Atmosphere through 4 | Scatter and display through 5 |
| 6 and 7 | Highlights and shaft mask at quarter width and height | Scatter through 6 | Display through 7 |
| 8 | Display-encoded result | Display | Loader |

This is the allocation in [Afterglow 4](../../downloads/afterglow-4.zip). Bindings 4 and 5 access the same pixels. The output of `scatter` must use another image because it samples a neighborhood. Its alpha stores a light mask, independent of surface opacity.

## Choose precision and dimensions

At 1920 × 1080, a full `rgba16f` image contains 16,588,800 bytes. A quarter-width, quarter-height version contains 1,036,800 bytes. Filtered reads of that smaller image work well for broad glow. They would soften a sharp material ID edge. For classification, prefer a native-size integer image or a normalized tag decoded with rounding.

Calculate storage using **rounded** dimensions, channel width and the number of physical images. Include both sides of [published history](../../reference/buffers/history.md). Account separately for alignment and device allocation limits.

## Determine the first legal read

Before the first consumer, every pixel it can sample needs a defined value. If a pass is optional, select a different consumer or provide a fallback writer. When only the edges turn black, inspect clamp mode, texel centers and dispatch coverage. When the entire resource is black, check its producer's condition and the sampled binding first.

[All resource fields](../../reference/fields.md) · [Texture file layout](../../reference/buffers/assets.md) · [Image usages](../../reference/buffers/images.md)
