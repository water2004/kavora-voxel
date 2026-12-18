# 14. Screen reflections

Stand by the far end of the street and face the colored wall. There is a bright strip of gold in front of you and blue sky in the puddle at its foot. We already have the wall's color and depth in memory. Can one pixel in the puddle find the right pixel on the wall?

Continue in your editable pack, or extract [Afterglow 13](../downloads/afterglow-13.zip) and work inside `kavora/`. This chapter builds a screen-space reflection. Keep a way to see **how much you trust a hit**. You'll use that value to combine two different tracing methods in the next chapter.

## 1. Decide which image the ray may read

Open `passes.json` and find `light`. It runs before the `translucent` marker. At that instant `original`, bound to `view.color`, contains the opaque image. `light` writes to a different image, `litGround`. Later water samples `litGround`, and `aerial` adds mist.

Use `original` for the ray color. It cannot contain the reflection currently being drawn. It also avoids reflecting the final bloom, hand and the camera path through our mist. The tradeoff is that you see the original opaque lighting on a hit. We won't try to reconstruct translucent layers from the front depth.

## 2. Give a missed ray a sky color

In `frame.json` replace `queries` with this object, keeping the other top-level entries.

```json
{
  "queries": {
    "medium": "camera.medium",
    "flash": "world.lightningFlash",
    "skyRed": "camera.skyColor.r",
    "skyGreen": "camera.skyColor.g",
    "skyBlue": "camera.skyColor.b",
    "storm": "world.thunder"
  }
}
```

Append these four strings, in order, to the end of the existing `parameters` array. These are four **entries** in that array.

```json
[
  "skyRed",
  "skyGreen",
  "skyBlue",
  "storm"
]
```

In `common.glsl` insert two members at the end of `Settings` after the line starting with `float faceReady`.

```glsl
    vec3 skyProbe;
    float storm;
```

The first three floats occupy the XYZ components of a new aligned group. `storm` occupies W. `camera.skyColor` gives us a color near the camera. It is a starting point for an analytic sky, so a reflected cloud will still be missing.

Create `programs/reflect.glsl` and start it with this function.

```glsl
vec3 skyReflection(vec3 r) {
    float elevation = sqrt(clamp(r.y, 0.0, 1.0));
    vec3 zenith = max(skyProbe, vec3(0.08, 0.13, 0.22));
    float daylight = smoothstep(-0.18, 0.25, sunXY.y);
    vec3 rim = mix(vec3(0.48, 0.61, 0.78), vec3(0.96, 0.45, 0.21), evening());
    vec3 sky = mix(rim, zenith, elevation) * (0.08 + 0.92 * daylight);
    return sky * (1.0 - 0.44 * rain - 0.25 * storm);
}
```

## 3. Ask which side of the depth surface we are on

Append this function to `reflect.glsl`.

```glsl
// A positive gap means the ray is behind the depth buffer at that UV.
bool screenGap(vec3 point, out vec2 uv, out float gap) {
    vec4 clip = vp * vec4(point, 1.0);
    if (clip.w <= 0.0) return false;
    uv = clip.xy / clip.w * 0.5 + 0.5;
    if (any(lessThanEqual(uv, vec2(0.0))) || any(greaterThanEqual(uv, vec2(1.0)))) return false;
    ivec2 p = ivec2(uv * vec2(viewSize));
    float z = texelFetch(depthTex, p, 0).r;
    if (z <= 0.0) {
        gap = -1e6;
    } else {
        vec2 center = (vec2(p) + 0.5) / vec2(viewSize);
        vec3 surface = kvViewPosition(center, z);
        gap = length(point - kvOpticalOffset()) - length(surface - kvOpticalOffset());
    }
    return true;
}
```

`point` is camera-relative in the same axes as `kvViewPosition`. We project it with `vp`, divide by W, then convert clip coordinates to texture coordinates. Reject points behind the eye or outside the image **before** converting to a texel index.

The sampled depth is nonlinear and reversed. A depth of zero means sky. For a surface we reconstruct the position at its actual texel center, then compare two distances measured from the same optical origin. Suppose the wall is five blocks away along this camera ray.

| Distance of the test point | Gap | Interpretation |
| --- | --- | --- |
| 4.7 blocks | −0.3 | The point is in front of the wall. Keep going. |
| 5.1 blocks | +0.1 | The point has gone behind the wall. Search the last interval. |
| 12 blocks | +7 | This might be a jump across a foreground silhouette. Verify it. |

The sentinel for the sky keeps the search moving. Returning `false` ends it when no further screen sample is usable.

## 4. Narrow the first crossing

Append the last function to `reflect.glsl`.

```glsl
vec4 screenHit(vec3 start, vec3 r) {
    float nearT = 0.0;
    vec2 uv;
    float gap;
    for (int i = 0; i < 48; ++i) {
        float farT = nearT * 1.065 + 0.065;
        if (!screenGap(start + r * farT, uv, gap)) break;
        if (gap >= 0.0) {
            for (int j = 0; j < 5; ++j) {
                float mid = (nearT + farT) * 0.5;
                if (!screenGap(start + r * mid, uv, gap)) return vec4(0.0);
                if (gap < 0.0) nearT = mid;
                else farT = mid;
            }
            if (!screenGap(start + r * farT, uv, gap)) break;
            vec2 edge = min(uv, 1.0 - uv);
            float confidence = smoothstep(0.0, 0.055, min(edge.x, edge.y));
            confidence *= 1.0 - smoothstep(0.05, 0.22, gap);
            confidence *= 1.0 - smoothstep(14.0, 19.0, farT);
            vec3 hit = textureLod(original, uv, 0.0).rgb;
            return vec4(linearize(hit), confidence);
        }
        nearT = farT;
    }
    return vec4(0.0);
}
```

The step grows with distance, which saves fetches far from the origin. When the gap first becomes positive, `nearT` and `farT` bracket a possible hit. Five bisections shrink that interval to one thirty-second of its length. The extra depth test at the chosen end gives us a final gap.

Return the sampled color in RGB and confidence in A. We reduce confidence near the edge of the image, across a large unresolved depth gap and near the end of the trace. These are choices for this scene. The loop counts balance cost and fidelity. Thin poles can still fall between samples, and the depth image can only describe the nearest surface.

## 5. Send a ray from the pavement

In `light.comp` add `#include "reflect.glsl"` after `#include "api/world.glsl"`. Keep `poolNormal`, the Fresnel calculation and `vec3 r = reflect(ray, normal);`. Replace the rest of the `film.y` branch, starting at `vec3 skyLight`, with these lines.

```glsl
                vec3 start = relative + vec3(0.0, 0.03, 0.0);
                vec4 screen = screenHit(start, r);
                vec3 reflection = mix(skyReflection(r), screen.rgb, screen.a);
                c = encode(mix(linearize(c), reflection, film.y * fresnel));
```

The short upward offset helps the ray clear the pavement that launched it. The inner mix decides which source to trust. The outer mix decides how much of the surface that reflection replaces. Keeping them separate means a failed trace can still produce a bright reflection at a grazing angle.

## 6. Make the failure easy to see

Try a low view along the wet street. Then tilt down slowly until only the base of the wall is visible. Temporarily replace the final assignment in the branch with `c = vec3(screen.a);`. White pixels found a plausible surface. Black pixels will use the sky even if the physical wall still exists.

Restore the assignment and compare the same movement. A reflection that fades into the sky near the edge follows the code. A reflection that moves in the opposite direction calls for checking `vp` and the sign of `ray`. A second manual Y flip would put the lookup on the wrong side of the screen.

![The wall remains in view, but the foreground is missing much of its reflected color.](../images/foil-screen.png)

The next lesson will use the dark part of that confidence view to decide where a second trace is worth doing.

[Camera transforms](../reference/uniforms/camera.md) · [View color and depth](../reference/buffers/view.md) · [Program order](../reference/programs/program-order.md)

[Download Afterglow 14](../downloads/afterglow-14.zip) · [Next → Beyond the screen](15-tracing.md)
