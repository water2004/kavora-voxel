# ObjectRef

```glsl
in uint ObjectRef;
```

**Valid programs**  `actor` and `hand` scene vertex shaders.\
**Format**  `R32_UINT`. Zero means no reference. A nonzero value is a one-based draw index.\
**Lifetime**  One frame, within the corresponding stream only.

Use this when a later graph pass needs to go from a pixel back to the draw that produced it. For a simple type check, [ObjectInfo](object-info.md) costs less in captured data because it doesn't require a mesh stream.

## Enable the matching stream

Add the program fragment to `scene.json`. Import the actor stream and the data attachment in `resources.json`. A hand program uses `scene.hands` and its own attachment.

```json
{
  "attachments": {
    "ownerRef": {
      "format": "r32ui"
    }
  },
  "programs": {
    "actor": {
      "vertex": "actor.vsh",
      "fragment": "actor.fsh",
      "attributes": [
        "ObjectRef"
      ],
      "targets": [
        "ownerRef"
      ]
    }
  }
}
```

```json
{
  "imports": {
    "actors": {
      "source": "scene.actors",
      "binding": 12
    },
    "refs": {
      "source": "attachment.ownerRef",
      "binding": 13,
      "missing": "zero",
      "valid": "hasRefs"
    }
  }
}
```

## Transfer the index without interpolation

In the actor vertex shader, forward the input to a free varying location. Use the same position and alpha test as the ordinary draw. In the data variant, attachment locations start at zero.

```glsl
#ifdef ACTOR_DATA
layout(location=7) in uint ObjectRef;
layout(location=7) flat out uint drawRef;
#endif
// In main, inside the same conditional
// drawRef = ObjectRef;
```

In the fragment data variant, declare `layout(location=7) flat in uint drawRef;` and `layout(location=0) out uint storedRef;`. After discarding uncovered fragments, assign `storedRef = drawRef;`. The ordinary color variant writes its usual color. Do not blend integer references.

## Read it in a graph program

Route `hasRefs` through [a push constant](../uniforms/push.md) before calling the function. If that flag is false, avoid addressing the one-pixel fallback with a screen coordinate.

```glsl
#include "api/actors.glsl"
layout(binding=KV_BIND_REFS) uniform usampler2D refs;
bool drawAt(ivec2 p, out ActorDraw draw) {
    uint ref = texelFetch(refs,p,0).r;
    if (ref == 0u || ref > actorCounts.x) return false;
    draw = actorDraw(ref - 1u);
    return true;
}
```

Subtract one **after** checking for zero. A missing reference would otherwise wrap to a large unsigned index. Use `handCounts.x` and `handDraw` for a hand reference. Never compare reference numbers across frames. Use [ObjectKey](object-key.md) when you need identity over time.
