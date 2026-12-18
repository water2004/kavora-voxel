# 20. Inspecting history

Look at a raindrop crossing a stationary wall. The wall's motion vector says the pixel stayed put. Its depth agrees. A temporal filter could reasonably keep most of the previous frame, even though the color changed for a completely different reason.

We'll give the filter a **reactive mask**, a number between zero and one that asks it to rely less on older samples. Then we'll build a split view to tell whether a problem starts in the mask or in the filter.

![The final image on the left and a warm visualization of history rejection on the right.](../images/rain-check.png)

Continue in your editable pack, or extract [Afterglow 19](../downloads/afterglow-19.zip) and work inside `kavora/`.

## 1. Decide who owns each alpha channel

Open the three programs below before editing them. Trace a pixel of wet stone through them. An alpha component only acquires meaning from the agreement between its writer and reader.

| Target | Alpha after this lesson | Last consumer |
| --- | --- | --- |
| `litGround`, binding 9 | How strongly a wet reflection could change | `aerial.comp` |
| `atmosphere`, binding 4 | Reflection weight where the ground is still visible | `combine.comp` |
| `weatherLayer`, binding 51 | Opacity of the falling rain or snow | `combine.comp` |
| `hdr`, binding 15 | Combined request to reduce history | `export.comp` or `resolve.comp` |
| `outputHDR`, binding 17 | Depth for next frame's rejection test | The next native resolve |

In `light.comp` add `float reflectionChange = 0.0;` immediately above the line that first reads `original` into `c`. Inside the wet branch, directly after calculating `fresnel`, insert the following line.

```glsl
reflectionChange = film.y * (0.25 + 0.75 * fresnel);
```

Replace the final store with `imageStore(litGround,p,vec4(c,reflectionChange));`. A reflective surface can be more dynamic than its motion vector even when it is perfectly still. This is a conservative estimate. It does not measure the actual change between two frames.

## 2. Carry the mask through the atmosphere

In `aerial.comp` move the declaration of `fogVolume` and the `sampleFog` function into a new file, `programs/sample_fog.glsl`. We will need the same calculation in a second program.

```glsl
layout(binding=55) uniform sampler3D fogVolume;

vec4 sampleFog(vec2 uv, float distanceToEye) {
    float slices = float(textureSize(fogVolume, 0).z);
    float end = sqrt(clamp(distanceToEye / fogLimit, 0.0, 1.0)) * slices;
    vec4 fog = textureLod(fogVolume, vec3(uv, (end - 0.5) / slices), 0.0);
    return mix(vec4(0.0, 0.0, 0.0, 1.0), fog, min(1.0, end * end));
}
```

Leave `#include "volume.glsl"` in place and include `"sample_fog.glsl"` directly below it. Replace the beginning of `main` up to, but excluding, `vec3 ray=kvViewRay(uv);` with the following.

```glsl
void main() {
    ivec2 p=ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p,viewSize))) return;
    vec2 uv=(vec2(p)+.5)/vec2(viewSize);
    float z=texelFetch(depthTex,p,0).r;
    float reactive = 0.0;
    vec3 c=linearize(texelFetch(original,p,0).rgb);
    if (solidValid>0. && z>0.) {
        // A changed pixel already includes a later layer, e.g. water or glass.
        vec3 before=texelFetch(beforeColor,p,0).rgb;
        if (all(equal(before, texelFetch(original, p, 0).rgb))) {
            vec4 ground = texelFetch(litGround, p, 0);
            c = linearize(ground.rgb);
            reactive = ground.a;
        }
    }
```

A water or glass draw can have changed the pixel since the opaque capture. In that case we keep the new layer's color and leave the ground mask at zero. The color equality test is a convenient approximation for these lessons. Two layers can produce the same color, so a dedicated coverage target is a better choice when you control both draws.

Replace the final store with `imageStore(atmosphere,p,vec4(c,reactive));`. In `combine.comp` keep the line that composites `layer.rgb`. Replace the last store with the following.

```glsl
    float reflection = texelFetch(air, p, 0).a;
    float reactive = clamp(max(flash, max(reflection, 4.0 * layer.a)), 0.0, 1.0);
    imageStore(hdr, p, vec4(c, reactive));
```

The strongest cause of change wins. A faint streak can move quickly, so we amplify its coverage. The clamp ensures that multiplying by one minus this mask can never give a negative history weight.

## 3. Send the same signal down both reconstruction paths

In `resolve.comp` find the line that calculates `float trust`. Insert this immediately after it and before mixing the old color.

```glsl
        float reactive = texelFetch(sourceHDR, p, 0).a;
        trust *= 1.0 - reactive;
```

Leave the final `vec4(c,z)` alone. On the next frame that depth is still needed. In `export.comp` replace the final call to `kvStoreFrame` and its old color read with these lines after `vec2 speed=motion(p,depth,valid);`.

```glsl
    vec4 source = texelFetch(sourceHDR, p, 0);
    kvStoreFrame(p, source.rgb, depth, speed, source.a, valid);
```

Native reconstruction now adjusts its own blend. When a loader reconstruction path is active, the same signal is provided as an input. The external algorithm decides how to consume it.

## 4. Add a channel selector

Append this option to `options.json` and merge the labels below into `lang/en_us.json`.

```json
{
  "key": "visualize",
  "choices": [
    0,
    1,
    2,
    3
  ],
  "initial": 0,
  "labels": [
    "ag.beauty",
    "ag.reactive",
    "ag.fog",
    "ag.drops"
  ]
}
```

```json
{
  "kv.option.visualize": "Inspect the frame",
  "kv.option.visualize.tip": "Compare the current image with an intermediate value on its right.",
  "ag.beauty": "Final image",
  "ag.reactive": "History rejection",
  "ag.fog": "Fog opacity",
  "ag.drops": "Drop coverage"
}
```

In `frame.json` add `inspect` at the end of `shared` and replace entry 14 in `parameters`, counting the first entry as zero. Here is the full affected group of four, starting at index 12.

```json
{
  "shared": {
    "inspect": "visualize"
  }
}
```

```json
[
  "hasOpaque",
  "mobile",
  "!inspect && published && !fresh && hasPrevious && !mediumChanged && travel<1 && changedSections==0",
  "0"
]
```

The condition prevents our native filter from smearing the visualization across frames while we inspect it. It does not turn off a separate loader upscaler. Use native resolution if you want to inspect the pack's own path in isolation.

## 5. Preserve a readable copy of this frame

Our inspector will write binding 15. It also needs the mask already stored there. In `resources.json` edit the existing image 15 to include `transferSrc`, then append image 58.

```json
{
  "images": [
    {
      "binding": 15,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled",
        "transferSrc"
      ],
      "sampled": 16
    },
    {
      "binding": 58,
      "format": "rgba16f",
      "usage": [
        "sampled",
        "transferDst"
      ],
      "sampler": "nearest",
      "when": "inspect != 0"
    }
  ]
}
```

The copy is from **this frame**. A `previous` image would be one frame late. Image 58 can be skipped when the inspector is off. In `passes.json` insert these two entries between `combine` and `export`.

```json
[
  {
    "name": "snapshot",
    "kind": "copy",
    "when": "inspect != 0",
    "copy": {
      "source": 15,
      "target": 58
    }
  },
  {
    "name": "inspect",
    "program": {
      "stages": {
        "compute": "inspect.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ],
    "when": "inspect != 0",
    "push": [
      {
        "type": "i32",
        "value": "inspect"
      }
    ]
  }
]
```

The copy uses the primary image bindings. The source and destination agree in format and dimensions. Both operations and the allocation share one condition. If the two conditions drift apart, a reader could run with no current snapshot.

## 6. Replace only the right half

Create `programs/inspect.comp`.

```glsl
layout(binding=58) uniform sampler2D snapshot;
layout(binding=51) uniform sampler2D weatherLayer;
layout(binding=15, rgba16f) uniform writeonly image2D hdr;
layout(push_constant) uniform Mode { int channel; } debugMode;
#include "volume.glsl"
#include "sample_fog.glsl"

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, viewSize))) return;
    if (p.x < viewSize.x / 2) return;
    vec4 originalHDR = texelFetch(snapshot, p, 0);
    float signal = originalHDR.a;
    if (debugMode.channel == 2) {
        signal = 0.0;
        if (fogSettings.y > 0.0) {
            float z = texelFetch(depthTex, p, 0).r;
            vec2 uv = (vec2(p) + 0.5) / vec2(viewSize);
            float d = z > 0.0 ? length(kvViewPosition(uv, z) - kvOpticalOffset()) : fogLimit;
            signal = 1.0 - sampleFog(uv, d).a;
        }
    }
    if (debugMode.channel == 3) signal = texelFetch(weatherLayer, p, 0).a;
    vec3 ink = mix(vec3(0.005), vec3(1.0, 0.55, 0.12), sqrt(signal));
    imageStore(hdr, p, vec4(ink, 1.0));
}
```

No invocation on the left writes anything. On the right we choose one scalar. Mode 1 reads the combined signal, mode 2 displays one minus fog transmission, and mode 3 isolates the opacity of falling weather. The square root makes small values easier to see. Because this runs before presentation, the colors still pass through tone mapping.

## 7. Read the result

Set **Inspect the frame** to **Drop coverage**. Only falling weather should light up on the right. Change to **History rejection**. The wet parts of the street should join the streaks. Change to **Fog opacity** and look from the pavement to the horizon. Brightness should grow with distance on a rainy day.

If the drop view works but the streaks vanish from the combined view, inspect the alpha written by `combine.comp`. If both views work yet a trail persists, inspect the path that actually resolves this frame. Return to **Final image** to judge motion with native history enabled again.

[Copies and conditions](../reference/programs/control.md) · [Motion and reconstruction](../reference/output/reconstruction.md)

[Download Afterglow 20](../downloads/afterglow-20.zip) · [Next → Adapting exposure](21-metering.md)
