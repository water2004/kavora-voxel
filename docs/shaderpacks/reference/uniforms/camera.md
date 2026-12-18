# Camera matrices and coordinates

```json
{
  "imports": {
    "camera": {
      "source": "frame.camera",
      "binding": 3
    }
  }
}
```

```glsl
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
```

**Available in**  Graph programs. The [camera header](../../../../src/main/resources/voxel/api/camera.glsl) contains block members. The [view header](../../../../src/main/resources/voxel/api/view.glsl) contains functions. Include them in that order, keeping the block anonymous so the functions can see the members.

## From a pixel to a surface

```glsl
vec2 uv = (vec2(p) + 0.5) / vec2(viewSize);
float z = texelFetch(depth, p, 0).r;
if (z > 0.0) {
    vec3 fromEye = kvViewPosition(uv, z);
    float distanceInBlocks = length(fromEye);
    vec3 localPoint = viewEye + fromEye;
    ivec3 cell = ivec3(floor(localPoint));
    ivec3 absoluteBlock = viewOrigin + cell;
}
```

`depth` is [`view.depth`](../buffers/view.md). UV starts at the bottom left in this convention. Window depth already lies in the range expected by `inverseVP`. Remap **XY only** from [0,1] to [−1,1]. The point returned by `kvViewPosition` is relative to the eye, expressed along world axes.

`viewOrigin` is an integer world position. `viewEye` is the eye offset from that origin. Keep floating point calculations local until you need an absolute block ID. At a negative coordinate, casting to integer before taking `floor` puts points in the wrong block.

## Directions and walking

```glsl
vec3 direction = kvViewRay(uv);
float horizon = 1.0 - abs(direction.y);
```

Use this for sky rays. View bobbing can put a translation in the projection. Normalizing a point on a near plane turns that translation into a false angular motion. `kvViewRay` subtracts `kvOpticalOffset()` first. A reconstructed surface already has the right position, so leave that offset in place for a world-space shadow lookup.

## Matrix and size conventions

| Name | Meaning |
| --- | --- |
| `vp`, `inverseVP` | Current jittered eye-relative transform and inverse |
| `previousVP` | Previous frame transform. Translate relative positions by `viewDelta` first |
| `cameraProjection`, `viewRotation` | Projection and view rotation for the current camera |
| `unjitteredProjection`, `previousProjection`, `previousViewRotation` | Camera matrices for motion calculations |
| `viewOrigin`, `previousViewOrigin` | Integer anchors for grid addressing |
| `viewDelta` | Current eye minus previous eye, in blocks |
| `viewSize`, `displaySize` | Render and output dimensions in pixels |
| `jitterPixels` | Current XY, previous ZW, in bottom-left render pixels |
| `previousFrameAvailable` | Zero after a discontinuity. Check your own [history](../buffers/history.md) as well |
| `externalReconstruction` | Indicates that the loader is performing reconstruction |

For a worked example of previous-frame projection, see [motion and reconstruction](../output/reconstruction.md).
