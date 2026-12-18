# Programs and execution order

**Selected by**  `pack.graph` and, optionally, `pack.scene`.\
**Entry point**  `void main()` in each GLSL stage.

A program tells the GPU what to do. A pass tells the loader when to run it and how much work to issue. Reusing a program file in several passes is valid. Each named operation has its own conditions, push constants and position in the array.

## Choose a program

| You need to… | Use | What determines the invocation count? |
| --- | --- | --- |
| Filter pixels or update a volume | [Compute program](compute.md) | Workgroup count × local size |
| Draw into your own depth or color image | [Graphics program](graphics.md) | Vertex and instance counts |
| Shade the vertices the game submits | [Scene program](scene-programs.md) | The original game draw |
| Preserve a same-frame source image | [Copy operation](control.md) | Both whole images, no shader |
| Build a ray scene or execute a matrix batch | [Optional operations](../world/capabilities.md) | Geometry plan or workspace |

## What the array means

For a graph-only filter chain, the entire contents of the file selected by `graph` can be as small as this.

```json
[
  {
    "name": "filter",
    "program": {
      "stages": {
        "compute": "filter.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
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

The first operation completes before the second consumes its result. Assigning a lower binding number to the display image won't change this order. API 8 doesn't infer scheduling from filenames, binding numbers or the order of keys in the resource file.

To insert a scene draw, declare `scene` in the manifest and place the `translucent` scene boundary between the operations. At this point a translucent program can consume the result of `filter` through a [named sampler](../../how-to/riverbed.md). The following operation can read the current view with that layer included.

## Rules for markers

- A pack with a scene file schedules exactly one `translucent` marker, even if its only replacement shader is opaque.
- Schedule `hand` after `translucent` when taking ownership of the hand layer, reading hand images or providing hand targets. A hand draw and a captured hand geometry stream are separate facilities.
- Markers have no conditions, program or work size. They may appear before the first operation or beside another marker. Leave at least one operation after the last marker.
- `opaque`, `actor` and `shadow` run as part of initial scene rendering. They have no graph marker.

See [a frame from capture to display](../../architecture/frame-order.md) for which images are available at each point.
