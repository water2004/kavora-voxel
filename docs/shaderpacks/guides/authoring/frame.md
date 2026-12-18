# Debug a value across one frame

Suppose the clouds jump when a shower ends. The calculation might be correct in GLSL while the wrong quantity reaches it. Trace one scalar from the game to the final pixel.

## Choose the input

The built-in `rain` is current precipitation intensity. `world.thunder` measures a storm and `world.lightningFlash` gives a discrete event. Neither supplies accumulated moisture. The [wet surface example](../../how-to/wetness.md) implements a slower response in the frame file.

## Inspect the layout

See [the four-value declaration](../../reference/uniforms/uniforms.md). Write a test pattern for one frame by changing the parameter expressions to four constants in order, `0.25`, `0.5`, `0.75` and `1`. In the shader, output the four values directly. If you see the wrong ordering, check that the shader uses floats and that a prelude has not already declared a different block.

The operator that reads a stored state determines which version it sees. Under `shared`, `prev.wet` is the last committed value. The name `wet` in `sceneParameters` is the result just calculated. A later pass's `store` cannot change the uniform block the game already bound.

## Inspect time

Run at two frame rates. After one half-life with a constant target, the difference from the target should be approximately half its initial value. Pause, switch dimensions and load a rainy world. A deliberate reset should begin at the stated initial expression. If the time evolution depends on frame count, examine where a fixed blend weight is applied.

[Available variables](../../reference/endpoints.md) · [Expression grammar and timing](../../reference/uniforms/expressions.md) · [Per-operation values](../../reference/uniforms/push.md)
