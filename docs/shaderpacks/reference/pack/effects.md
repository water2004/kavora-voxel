# Built-in effects

**Location**  `host` inside `pack.json`.\
**Default**  The game continues to supply its normal effects.

```json
{
  "host": {
    "owns": [
      "sky.clouds",
      "overlay.vignette"
    ],
    "visibility": {
      "terrain": "render_distance"
    }
  }
}
```

`owns` transfers responsibility for the listed result to your pack. In this example, you can draw a custom cloud layer and apply your own vignette without seeing a second copy. You must provide the desired result yourself. Claiming the effect does not allocate an input.

| ID | What changes | Pack-side work |
| --- | --- | --- |
| `sky.clouds` | The stock cloud layer is suppressed. | Composite cloud light and opacity against the visible world. |
| `weather.precipitation` | The stock rain and snow draw is suppressed. | Use weather state or `scene.precipitation` to draw your own. |
| `particles.rain_splash` | The game stops adding this splash effect. | Draw splashes or leave them out. |
| `particles.underwater` | Suppresses the corresponding underwater particles. | Decide whether your underwater medium needs them. |
| `overlay.water` | Disables the stock water overlay. | Use `camera.medium` to control underwater shading. |
| `overlay.vignette` | Disables the stock edge darkening. | Apply your vignette once in the final color path. |
| `layer.forward` | Separates forward color and depth. Requires a scene. | Read and composite the separated layer with its coverage. |
| `layer.hand` | Gives the pack responsibility for the first-person hand. Requires a scene. | Insert the hand marker and composite the layer or export a foreground. |

## Terrain visibility

`host.visibility.terrain` accepts `vanilla` or `render_distance`. Choose the latter when your pack supplies its own atmospheric visibility and needs terrain retained out to the player's render distance. The distance at which fog becomes opaque and the distance at which the host stops submitting geometry answer different questions.

## Diagnose double composition

If a hand looks translucent, disable the pack's hand blend briefly. A hand that remains visible means it may already be in the image. Inspect the [presentation contract](../output/presentation.md) before adding it again. For a vignette, compare a corner to the center with your own final pass disabled. [Rain Study](../../../../examples/shaderpacks/rain-study/kavora/pack.json) takes ownership of the vignette while preserving its own final shading.
