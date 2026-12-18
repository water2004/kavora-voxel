# Conditions and copies

**Location**  A named operation in the graph array.\
**Evaluation**  Capability checks determine whether a program is available. Expressions choose whether an available operation runs this frame.

## Conditional work

```json
{
  "name": "sky",
  "program": {
    "stages": {
      "compute": "sky.comp"
    }
  },
  "when": "daylight",
  "changes": [
    "sunAngle",
    "rain",
    "w",
    "h"
  ],
  "work": [
    "w/8",
    "h/8"
  ]
}
```

The operation can run the first time its condition is true and whenever a listed result changes. A continuously varying angle can trigger it every frame. Use `once:true` for an invariant lookup table. After resource recreation the initial contents need to be produced again. When a normal condition turns off, the change cache can be invalidated. A completed `once` operation retains its completed state until reset.

`requires` is an array of capability paths. A program that requires an extension belongs behind this check. A runtime `when` flag by itself can't make an unsupported shader compile. Add a fallback writer for any destination that will be sampled on other devices.

`store` writes named persistent state after an operation runs. A skipped pass writes nothing. `checkpoint` is a numeric expression controlling submission boundaries. It does not rearrange the array. Leave it at zero unless you have a measured reason to split work.

## Copy a current image

Suppose you need the original image around a region that the next pass will replace. Declare two compatible images. A whole-image copy preserves the current contents before that replacement.

```json
{
  "images": [
    {
      "binding": 4,
      "format": "rgba16f",
      "usage": [
        "storage",
        "transferSrc"
      ]
    },
    {
      "binding": 6,
      "format": "rgba16f",
      "usage": [
        "sampled",
        "transferDst"
      ]
    }
  ]
}
```

```json
{
  "name": "snapshot",
  "kind": "copy",
  "copy": {
    "source": 4,
    "target": 6
  }
}
```

A later shader can read `layout(binding=6) uniform sampler2D snapshot;`. Both IDs must refer to different primary images of the same format, dimension and size. No scaling, cropping, conversion or shader is involved. A resolve target is private to its reconstruction path.

## Choose the cheapest correct version

Use fixed-function blending for a supported blend into a loaded attachment. Use a single storage image only if each invocation owns one pixel and doesn't need neighbors' previous values. For a blur, read A and write B, then swap roles in a second pass. Use [history](../buffers/history.md) only if the intended input was published in an earlier frame.
