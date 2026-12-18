# 21. Adapting exposure

Stand in a dim doorway. Look down at the stone, then step outside and look at the bright sky. A fixed exposure that keeps the clouds visible can leave the doorway dark. A new exposure calculated from scratch every frame can flicker when a torch crosses the center of the image.

Continue in your editable pack, or extract [Afterglow 20](../downloads/afterglow-20.zip) and work inside `kavora/`. We will meter a sparse grid of samples, combine them on the GPU and save a single number between frames. You already used a three-dimensional history for wetness. A one-pixel history follows the same rules.

## 1. Pick a point in the frame to measure

Find `combine` and `snapshot` in `passes.json`. Put the following operation between them.

```json
{
  "name": "meter",
  "program": {
    "stages": {
      "compute": "meter.comp"
    }
  },
  "work": [
    "1",
    "1"
  ]
}
```

At this moment the HDR image includes the weather. It has no split-screen visualization, foreground hand or final exposure. Sampling the **exposed** output would feed our own adjustment into the next measurement. Sampling after `inspect` would make the room change brightness whenever we switched diagnostic channels.

`work` counts workgroups. A single group still launches 64 invocations because `common.glsl` declares a local size of 8 × 8. We'll use all of them to write one answer.

## 2. Reserve one floating-point texel

Append this entry to `images` in `resources.json`.

```json
{
  "images": [
    {
      "binding": 59,
      "format": "r32f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 60,
      "size": [
        "1",
        "1"
      ],
      "sampler": "nearest",
      "previous": 61,
      "samplePrevious": true,
      "valid": "meterReady",
      "publish": "meter"
    }
  ]
}
```

Binding 59 is the writable view. Binding 60 lets the final color pass read the current value. Binding 61 lets the meter read the last published value. We use a signed floating-point format because the result is measured in exposure stops and can be negative.

## 3. Allow manual and automatic exposure to work together

Append this option in `options.json`.

```json
{
  "key": "adapt",
  "unit": "PCT",
  "min": 0,
  "max": 100,
  "step": 5,
  "initial": 70,
  "preserveHistory": true
}
```

Add these labels to `lang/en_us.json`.

```json
{
  "kv.option.adapt": "Eye adaptation",
  "kv.option.adapt.tip": "Mix a slowly metered exposure with the manual setting."
}
```

The control changes how much of the correction is applied **after** reconstruction. The measurement keeps running at zero strength. That lets the player turn adaptation back up without waiting for a cold start. It also makes `preserveHistory` appropriate here. A setting that changed the meaning or dimensions of the stored pixels would need a different policy.

In `frame.json` replace the four `parameters` entries at indices 20 through 23 with the following. The first one stays `hasRainFace`.

```json
[
  "hasRainFace",
  "meterReady && !fresh && hasPrevious",
  "adapt/100",
  "0"
]
```

In `common.glsl` replace the line beginning `float faceReady` inside `Settings`.

```glsl
    float faceReady, hasMeter, adaptation, spareC;
```

## 4. Combine 576 samples in a single group

Create `programs/meter.comp`.

```glsl
layout(binding=16) uniform sampler2D linearScene;
layout(binding=59, r32f) uniform writeonly image2D meterNow;
layout(binding=61) uniform sampler2D meterThen;
shared vec2 sums[64];

void main() {
    uint lane = gl_LocalInvocationIndex;
    vec2 partial = vec2(0.0);
    for (uint i = lane; i < 32u * 18u; i += 64u) {
        vec2 uv = (vec2(i % 32u, i / 32u) + 0.5) / vec2(32.0, 18.0);
        float Y = luma(textureLod(linearScene, uv, 0.0).rgb);
        vec2 offset = uv - 0.5;
        float weight = exp(-5.0 * dot(offset, offset));
        partial += vec2(log2(max(Y, 0.001)), 1.0) * weight;
    }
    sums[lane] = partial;
    barrier();
    for (uint stride = 32u; stride != 0u; stride >>= 1u) {
        if (lane < stride) sums[lane] += sums[lane + stride];
        barrier();
    }
    if (lane == 0u) {
        float average = sums[0].x / sums[0].y;
        float target = clamp(log2(0.14) - average, -1.7, 1.7);
        float ev = target;
        if (hasMeter > 0.0) {
            float last = texelFetch(meterThen, ivec2(0), 0).r;
            float lifetime = target < last ? 0.28 : 0.95;
            ev = mix(target, last, exp2(-stepSeconds / lifetime));
        }
        imageStore(meterNow, ivec2(0), vec4(ev));
    }
}
```

Read the program in three parts.

**Distribute the samples.** Lane 0 handles positions 0, 64, 128 and so on. Lane 1 starts at 1. A 32 × 18 grid gives nine samples to each of 64 lanes. The weight favors the center while leaving the edges some influence. We take the logarithm after clamping very dark samples above zero. Doubling the luminance then changes the result by one unit.

**Reduce the partial sums.** Each lane writes a pair containing weighted log luminance and total weight. After the first barrier the first 32 lanes each add one partner. Then 16 lanes work, then eight, down to one. Every lane must reach every barrier, including a lane that no longer has any addition to do. Moving `barrier()` into the `if (lane < stride)` block would break that guarantee.

**Adapt the result.** Lane zero divides the two totals. Suppose the weighted geometric mean is 0.07. The target of 0.14 is one stop brighter, so the correction is +1. A bright outdoor view calls for a smaller correction. Our example reduces exposure faster than it raises it. The clamp keeps a tiny dark recess from turning the outside world white.

This pattern works because every partial sum belongs to one group. Increasing `work` to cover a larger image would create independent shared arrays and multiple writers to the same pixel. For a large histogram, reduce each group to a separate intermediate record and combine those in another operation.

## 5. Apply the correction once

Open `grade.glsl`. Insert the meter declaration just above `vec3 film`. Replace the opening of that function through the line defining `x` with this excerpt. Keep the tone curve starting at `vec3 mapped`.

```glsl
layout(binding=60) uniform sampler2D meter;
vec3 film(vec3 c) {
    float stops = texelFetch(meter, ivec2(0), 0).r;
    vec3 x = c * exposure * exp2(stops * adaptation) * 0.84;
```

The existing exposure slider remains a manual multiplier. At full adaptation, one positive stop doubles the light going into the curve. At half adaptation it multiplies by about 1.41. At zero, `exp2(0)` is one. Earlier HDR buffers and the temporal history keep their original units.

## 6. Run a repeatable doorway test

Set **Eye adaptation** to zero. Walk from the doorway into the open while facing the same direction. Repeat at 100. Watch the stone next to the doorway as you turn towards the sky. It should darken smoothly. Turn back into the room. The slower recovery should now be noticeable.

For a numerical check, temporarily replace the assignment to `target` in `meter.comp` with `float target = 1.0;`. After it settles, a full adaptation strength should have the same pre-curve multiplier as adding one manual stop at zero adaptation. Restore the measured target. If the split view changes exposure, check the position of `meter` relative to `snapshot`.

[History publication](../reference/buffers/history.md) · [Compute workgroups](../reference/programs/compute.md) · [Settings](../reference/pack/settings.md)

[Download Afterglow 21](../downloads/afterglow-21.zip) · [Next → Resource pack materials](22-lab.md)
