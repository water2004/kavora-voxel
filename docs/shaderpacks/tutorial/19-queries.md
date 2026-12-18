# 19. Optional ray queries

Stand behind a tree in the rain and look towards the low sun. A single shadow texel may cover several tiny gaps in the canopy. When a beam of light crosses that texel, our current mist shader can only use the depth it finds there. A triangle query can ask a more specific question. Does this ray pass through an opaque part of the leaf texture?

Continue in your editable pack, or extract [Afterglow 18](../downloads/afterglow-18.zip) and work inside `kavora/`. We'll add a second way to answer that one question. The grid, integration and final composition from lesson 18 stay the same. You can finish the chapter on a device without ray queries.

## 1. Separate permission, readiness and coverage

Three decisions happen at three different times.

| Decision | Available information | Consequence |
| --- | --- | --- |
| Before the game supplies geometry | Device support, options, dimension | Request terrain only when it may be useful. |
| While recording the graph | Whether a build is ready this frame | Select one writer for the fog coefficients. |
| Inside a froxel | Whether its starting section has a mesh | Use the triangle test here or keep the shadow map result. |

Open `frame.json` and add this top-level object.

```json
{
  "device": {
    "canTrace": "vulkan.rayQuery"
  }
}
```

In `options.json` append this option. Its key is an expression variable. `enabled` ties the control to the density setting, while `capability` tells the menu which device feature it needs.

```json
{
  "key": "preciseFog",
  "unit": "TOGGLE",
  "min": 0,
  "max": 1,
  "step": 1,
  "initial": 1,
  "capability": "vulkan.rayQuery",
  "deferred": true,
  "enabled": "fogDensity > 0"
}
```

Merge the following labels into `lang/en_us.json`.

```json
{
  "kv.option.preciseFog": "Trace fog shadows",
  "kv.option.preciseFog.tip": "Test leaves against the atlas in the rain volume when the device supports ray queries."
}
```

`deferred` lets the setting take effect on application. Changing the capture policy is a more substantial change than adjusting a scalar after data has been captured.

## 2. Declare the build inputs

Add these imports in `resources.json`. Keep the existing `atlas` import at binding 36.

```json
{
  "imports": {
    "accel": {
      "source": "ray.scene",
      "binding": 56
    },
    "rayData": {
      "source": "ray.sections",
      "binding": 57
    }
  }
}
```

`ray.scene` supplies the acceleration structure. `ray.sections` supplies the anchor, section coverage and geometry records that identify the faces being tested. The pack specifies which triangles and attributes are worth preserving. The loader creates the device resources.

In `passes.json` find `inject` between the translucent marker and `integrate`. Replace that **single** entry with these three, in order.

```json
[
  {
    "name": "build",
    "kind": "acceleration",
    "captureWhen": "canTrace && preciseFog && daylight && fogDensity > 0",
    "when": "trace && useVolume",
    "triangles": {
      "ranges": [
        {
          "layer": "solid",
          "mode": "opaque"
        },
        {
          "layer": "cutout",
          "mode": "candidate"
        }
      ],
      "payload": "candidates",
      "attributes": [
        "uv"
      ]
    }
  },
  {
    "name": "injectRays",
    "program": {
      "stages": {
        "compute": "inject.comp"
      }
    },
    "work": [
      "w/64",
      "h/64",
      "32"
    ],
    "when": "useVolume && rays",
    "requires": [
      "vulkan.rayQuery"
    ],
    "extensions": [
      "GL_EXT_ray_query",
      "GL_EXT_buffer_reference2"
    ],
    "defines": [
      "QUERY_SHADOWS"
    ]
  },
  {
    "name": "inject",
    "program": {
      "stages": {
        "compute": "inject.comp"
      }
    },
    "work": [
      "w/64",
      "h/64",
      "32"
    ],
    "when": "useVolume && !rays"
  }
]
```

`captureWhen` requests geometry early enough for the game to provide it. It deliberately omits the instantaneous rain level so that the first wet frame can have geometry available. The build itself checks `trace && useVolume`. `trace` means the capture was allowed and requested. `rays` is the result available **after** the build.

Read the two lighting conditions side by side. In wet air exactly one of `rays` and `!rays` can select a writer. On dry frames neither writer nor the reader runs. `requires` keeps a device without the feature from having to compile a ray query variant. The extension lines and the define belong to that variant alone.

## 3. Decide what counts as a blocker

Solid terrain can stop the ray immediately. Cutout terrain must let our shader inspect an intersection before accepting it. The `candidate` mode and `payload` retain the attributes we need for that decision. In this lesson that means UVs. Glass, other translucent terrain and moving actors are outside this build.

Create `programs/query.glsl`.

```glsl
#include "api/geometry.glsl"
layout(binding=KV_BIND_ATLAS) uniform sampler2D atlas;

float meshVisibility(vec3 pos, vec3 dir) {
    vec3 origin = pos + vec3(viewOrigin - rays.anchor.xyz);
    rayQueryEXT ray;
    rayQueryInitializeEXT(ray, rayScene, gl_RayFlagsTerminateOnFirstHitEXT,
                          255u, origin, 0.002, dir, 56.0);
    while (rayQueryProceedEXT(ray)) {
        uint instance = rayQueryGetIntersectionInstanceCustomIndexEXT(ray, false);
        uint geometry = rayQueryGetIntersectionGeometryIndexEXT(ray, false);
        uint triangle = rayQueryGetIntersectionPrimitiveIndexEXT(ray, false);
        RayFace f = rayFace(instance, geometry, triangle);
        vec2 uv = rayUv(f, rayQueryGetIntersectionBarycentricsEXT(ray, false));
        if (textureLod(atlas, uv, 0.0).a > 0.5) rayQueryConfirmIntersectionEXT(ray);
    }
    bool miss = rayQueryGetIntersectionTypeEXT(ray, true) == gl_RayQueryCommittedIntersectionNoneEXT;
    return miss ? 1.0 : 0.0;
}
```

Follow one ray from a froxel. Its point is relative to `viewOrigin`. The acceleration structure uses `rays.anchor`, so we subtract the integer origins and add the small difference to the point. In the loop the three indices identify the candidate triangle. Its barycentric coordinates interpolate a texture UV. For comparison, `rayUv(f, 0u)` gives the first corner only. If the texel is transparent, continuing the loop lets the ray pass through.

The alpha threshold of 0.5 and the 56-block segment are choices for this example. Different materials may need their own cutout rules. Terminating on the first accepted intersection is appropriate for a yes-or-no shadow. A nearest-surface shader would need a different termination policy.

## 4. Change just the visibility test

In `inject.comp` insert this guard immediately above `float sunVisibility`. Keep the original function for the other variant and for uncovered regions.

```glsl
#ifdef QUERY_SHADOWS
#include "query.glsl"
#endif
```

In `main` replace the single line beginning `float solar =` with the following block. Leave `vec3 sky` and everything below it alone.

```glsl
    float visibility = sunVisibility(relative);
#ifdef QUERY_SHADOWS
    ivec3 section = (ivec3(floor(pos)) + viewOrigin) >> 4;
    if (sunXY.y > 0.0 && meshPresent(section)) {
        visibility = meshVisibility(pos, vec3(sunXY, 0.0));
    }
#endif
    float solar = smoothstep(0.0, 0.28, sunXY.y) * visibility;
```

`section` is in absolute section coordinates. `meshPresent` checks the **start** of this ray. A ray can still cross an unloaded section farther along. In a production pack you might shorten the range near the coverage edge or blend towards a more distant shadow source.

## 5. Verify both paths

Run the same rainy view with **Trace fog shadows** off and on, applying the option each time. Choose a low sun and put a cutout canopy between it and the camera. The expected change is in the mist. Surface shadows still come from lesson 7, so a change in the paving alone would be a reason to check which output you modified.

For a decisive test, temporarily insert `incoming = vec3(1.0, 0.0, 0.0);` inside a `#ifdef QUERY_SHADOWS` guard just before the store in `inject.comp`. Red fog identifies that compiled variant even in a scene where both methods agree. Remove the test.

The published checkpoint was also exercised in two Vulkan device configurations on the same RTX 5060 Laptop GPU. With queries available the wet scenes recorded work in `injectRays`. With the feature disabled at device creation the same scenes used `inject`. A dry control skipped both. This checks branch selection on that device. Comparing performance would also require counting capture and build work.

[GPU features and fallbacks](../reference/world/capabilities.md) · [Ray geometry and attributes](../guides/rendering/advanced.md)

[Download Afterglow 19](../downloads/afterglow-19.zip) · [Next → Inspecting history](20-inspector.md)
