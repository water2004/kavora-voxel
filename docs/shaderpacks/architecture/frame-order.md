# The lifetime of a frame

A pack can intercept the game's own draws and schedule additional GPU work around them. The central question is **what has finished drawing when a shader reads an image?** A name like `view.color` identifies a live target. Its contents change as the game draws into it.

## A graph-only frame

With no `scene` file, Minecraft draws the world, then Kavora runs the pack's passes from top to bottom. The [Amber pack](overview.md) reads `view.color` at this point. It can tint a lake, but it cannot recover the undistorted color of a rock already hidden by the water.

## A frame with scene programs

For a pack that handles terrain, water and the first-person hand, a typical frame looks like this. The names `light`, `shade` and `display` are chosen by the author.

```text
Game             Draw opaque blocks and supported actors
                 Save requested opaque snapshots
Graph  light     Read surface data, write lit terrain
Game             Draw translucent terrain, sample lit terrain
Graph  shade     Read the view with water, compute linear HDR
Graph  resolve   Reconstruct the world, if requested
Game             Draw the hand into its own layer, if requested
Graph  display   Write the display image and optional foreground
Loader           Present, composite owned layers and commit history
```

The game controls the first draws. The pack places later draws by inserting **markers** in the graph. The following fragment shows the order, with the program files and work sizes filled in. Each program is still responsible for the image it writes.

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
    ]
  },
  {
    "scene": "translucent"
  },
  {
    "name": "shade",
    "program": {
      "stages": {
        "compute": "shade.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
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
    "scene": "hand"
  },
  {
    "name": "display",
    "program": {
      "stages": {
        "compute": "display.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

A pass named `resolve` gains special meaning only when selected by `resources.presentation.resolve`. Likewise a pass named `water` doesn't draw water. The `scene` marker asks the game to perform that draw. For a complete graph with the declarations that go with it, inspect [Layer Study](../../../examples/shaderpacks/layers/kavora/passes.json).

## When can a program read an image?

| Resource | Before `translucent` | After `translucent` | After `hand` |
| --- | --- | --- | --- |
| `view.color` | Current main image before this draw | Current main image including translucent terrain | Main image. A separately captured hand has its own layer. |
| `opaque.color` | Frozen at the end of opaque drawing | Same snapshot | Same snapshot |
| `attachment.skyLight` written by opaque only | Available if the draw produced it | Same data | Same data |
| Attachment first written by translucent | Too early | Available subject to capture | Same data unless another permitted draw updated it |
| `hand.color` | Too early | Too early | Captured hand or the declared missing policy |
| Published history | Last successful publication | Same read image | Same read image |

This table assumes the corresponding resources were requested. A marker can execute with no visible geometry. Check the missing policy on the import. An optional image that wasn't drawn is different from a real image full of black pixels.

## When are expressions evaluated?

1. **Before world extraction**, options, device aliases, dimension flags and grid counts can determine whether to capture acceleration data.
2. **Before the first draw**, game queries, clocks, early state and `shared` determine the scene block, image sizes and early conditions. You can size an image from `w`. You cannot size it from the number of actors that will be captured later.
3. **After initial capture**, counts, validity flags and derived `variables` become available for graph parameters, buffer sizes and work counts. Only inputs already produced can supply a parameter at this time.
4. **During execution**, each operation evaluates its own condition, work, push constants and state updates. A later pass can read a state value written by an earlier one. This does not rewrite a previously assembled uniform block.
5. **After a successful frame**, published images and persistent scalar values become candidates for the next frame. Resources can be recreated on resize or reload. Check the validity of each history independently.

## Three different meanings of “previous”

To sample the world **before water in this frame**, request `opaque.color` or save your own earlier pass result. To sample neighboring pixels **before a filter overwrites them**, write a second image or use a same-frame copy. To reuse the **last completed frame**, allocate a [history pair](../reference/buffers/history.md). Choosing the last option for refraction gives the riverbed a one-frame lag when you turn.
