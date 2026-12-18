# Port an Iris shader pack

Start with [Rain Study](iris-example.md) if this is your first port. For a full pack, fix one upstream version, profile and dimension. Make a copy you can inspect without modifying the original. Check redistribution permission before shipping any upstream code or assets.

## Trace the picture backwards

Open the original final program. For each input, find the most recent writer under the selected profile. Continue until you reach game draws, assets or last frame's history. Include fallback programs and conditional includes. A macro definition alone cannot tell you whether a feature contributes to the final image.

For every active stage record the input version, color space, depth convention, output channels, clear or load behavior and flip point. Then replay the list forwards. A `colortex` name can identify several successive versions of the picture.

## Choose a host interface

| Original requirement | API 8 implementation | What to verify |
| --- | --- | --- |
| Terrain attributes | [Game stage inputs](../reference/attributes/attributes.md) | UV center, tangent basis and cutout |
| `block.properties` classification | [Surface tags and block attributes](../how-to/materials.md) | Distinguish fast tags from persistent state IDs |
| Per-frame uniforms and smooth values | [Queries](../reference/uniforms/queries.md) and [state](../reference/uniforms/expressions.md) | Units, clock and reset |
| Composite or deferred programs | [Compute or graphics operations](../reference/programs/program-order.md) | Derivatives, work size, blending and sampler state |
| Same-frame flip | Two images or a [copy](../reference/programs/control.md) | Read the intended writer with no frame of delay |
| Persistent history | [Publish](../reference/buffers/history.md) | Exact update point and skipped passes |
| Terrain and actor shadow map | [Graphics programs](../reference/programs/graphics.md) | Same light transform, warp, colored layers and alpha |
| Hand after reconstruction | [Foreground](../reference/output/presentation.md) | Coverage and optical motion |

## Keep the original algorithm identifiable

For a port of a cloud model, keep density, altitude, phase function and scattering weights traceable to the upstream program. If it uses persistent moisture, implement the same response in the frame file. Replacing it with current rain changes the result. If a shadow function is declared but the chosen branch never calls it, enabling it adds a new effect.

Likewise, changing the voxel implementation can change thin geometry. Validate stairs, fences, emissive faces and transparent corners. A shape that is more detailed can still differ from the upstream algorithm. Treat deliberate changes as separate choices.

## Match frames

Compare the same view and time with the same resource pack. Check the Overworld, Nether and End. Watch straight walking, fast turning, teleporting, weather transitions and a hand against a high-contrast background. Inspect each output in order and identify the first differing buffer. Record unsupported branches and unmeasured cases explicitly.
