# 18. Light in the mist

Take a torch into the rain at dusk. The pavement lights up, but the space between your hand and a dark wall remains empty. A surface shader can only add light at the wall. To see a pool of light hanging in the mist, we need to evaluate the air along the way.

Continue in your editable pack, or extract [Afterglow 17](../downloads/afterglow-17.zip) and work inside `kavora/`. We'll divide the camera view into a three-dimensional grid. Each small volume, often called a **froxel**, stores lighting and extinction. A second pass will add up the light from the eye to each slice. Every surface can then look up the result at its own distance.

## 1. Give the effect a control and an off state

Append this entry to the `options` array in `options.json`.

```json
{
  "key": "fogDensity",
  "min": 0,
  "max": 200,
  "step": 5,
  "unit": "PCT",
  "initial": 95
}
```

Merge these keys into `lang/en_us.json`.

```json
{
  "kv.option.fogDensity": "Rain mist",
  "kv.option.fogDensity.tip": "Density of the local fog volume in rain."
}
```

In `frame.json` add `useVolume` at the end of `shared`. Here is that section with the earlier expressions intact.

```json
{
  "shared": {
    "halfLife": "rain > prev.wet ? 3 : 24",
    "wet": "rain + (prev.wet - rain) * pow(0.5, gameDelta / halfLife)",
    "useVolume": "daylight && !medium && rain > 0.001 && fogDensity > 0"
  }
}
```

`daylight` indicates a dimension with a daylight cycle. It can be true after sunset. `medium` helps us avoid adding rain mist underwater. Append the following four entries to `parameters`.

```json
[
  "fogDensity/100",
  "useVolume",
  "0",
  "0"
]
```

In `common.glsl` add `vec4 fogSettings;` to the end of `Settings`, after `float storm;`. The X component is a density multiplier. Y tells the reader whether the volume will be populated. Z and W are reserved for now. One expression drives both passes and the final sampling branch.

## 2. Size the grid

Append these two images to `resources.json`.

```json
{
  "images": [
    {
      "binding": 52,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 53,
      "size": [
        "w/8",
        "h/8",
        "32"
      ]
    },
    {
      "binding": 54,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 55,
      "size": [
        "w/8",
        "h/8",
        "32"
      ]
    }
  ]
}
```

At a render size of 1280 × 720 the grid is 160 × 90 × 32. Two images of eight bytes per texel take 7,372,800 bytes, about 7.03 MiB, before device allocation overhead. A smaller screen tile improves the silhouette of a light shaft but increases the number of cells in **both** horizontal dimensions.

Create `programs/volume.glsl`.

```glsl
const float fogLimit = 48.0;

float sliceDistance(float t) {
    return fogLimit * t * t;
}
```

A linear division of 48 blocks into 32 slices would make the first slice 1.5 blocks deep. Instead, squaring the normalized coordinate puts the halfway slice at 12 blocks. That leaves half our samples near the viewer, where a hand-held light changes quickly with distance.

## 3. Put light and extinction into each cell

Create `programs/inject.comp`.

```glsl
#include "volume.glsl"
#include "api/world.glsl"
#include "api/lights.glsl"
#include "sun.glsl"
layout(binding=13) uniform sampler2D shadowMap;
layout(binding=52, rgba16f) uniform writeonly image3D coefficients;

float sunVisibility(vec3 relative) {
    vec3 q = sunClip(relative, sunXY);
    if (any(greaterThanEqual(abs(q.xy), vec2(1.0)))) return 1.0;
    float depth = textureLod(shadowMap, q.xy * 0.5 + 0.5, 0.0).r;
    return depth <= q.z + 0.001 ? 1.0 : 0.0;
}

vec3 lampLight(vec3 pos) {
    if (useMoving <= 0.0 || !worldContains(ivec3(floor(pos)))) return vec3(0.0);
    uvec2 span = movingRange(pos);
    vec3 sum = vec3(0.0);
    for (uint i = span.x; i < span.y; ++i) {
        uint at = movingData.words[i];
        vec4 lamp = movingRecord(at);
        vec3 delta = lamp.xyz - pos;
        float r2 = dot(delta, delta);
        float falloff = max(0.0, 1.0 - r2 / 196.0);
        sum += movingRecord(at + 4u).rgb * (4.0 * lamp.w * falloff * falloff / (0.5 + r2));
    }
    return sum;
}

void main() {
    ivec3 p = ivec3(gl_GlobalInvocationID);
    ivec3 size = imageSize(coefficients);
    if (any(greaterThanEqual(p, size))) return;
    vec3 uvw = (vec3(p) + 0.5) / vec3(size);
    vec3 dir = kvViewRay(uvw.xy);
    vec3 relative = kvOpticalOffset() + dir * sliceDistance(uvw.z);
    vec3 pos = viewEye + relative;
    float sigma = 0.018 * rain * outdoors * fogSettings.x;
    uvec2 cell = worldCell(ivec3(floor(pos)));
    float openness = worldResident(cell) ? worldSkyLight(cell) : 1.0;
    float phase = 0.35 + 1.65 * pow(max(0.0, dot(dir, vec3(sunXY, 0.0))), 6.0);
    float solar = smoothstep(0.0, 0.28, sunXY.y) * sunVisibility(relative);
    vec3 sky = mix(vec3(0.025, 0.045, 0.09), vec3(0.26, 0.35, 0.47),
                   smoothstep(-0.16, 0.25, sunXY.y));
    vec3 incoming = sky * openness + lampLight(pos);
    incoming += vec3(0.38, 0.3, 0.22) * phase * solar * (1.0 - 0.6 * storm);
    imageStore(coefficients, p, vec4(incoming * 0.85, sigma));
}
```

Read `main` starting from the position. `kvViewRay` points through the center of the tile. `kvOpticalOffset` puts the origin at the eye used by the projection. The shadow projection takes the camera-relative point, while the block and moving-light APIs take `viewEye + relative`.

The RGB term is the color the air tends towards as the segment becomes opaque. We approximate it with sky illumination weighted by local skylight, nearby moving lights and a forward-weighted solar term. The lamp loop reads the moving-light data from lesson 6, so use a **held** torch to test it. A placed lantern belongs to a different data set. The directional weight is an artistic approximation.

Alpha stores an extinction coefficient in inverse blocks. It is still independent of segment length. Multiplying the incoming light by distance here would count the length again in the integration pass.

## 4. Integrate from front to back

Create `programs/integrate.comp`.

```glsl
#include "volume.glsl"
layout(binding=53) uniform sampler3D coefficients;
layout(binding=54, rgba16f) uniform writeonly image3D integratedFog;
void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec3 size = imageSize(integratedFog);
    if (any(greaterThanEqual(p, size.xy))) return;
    float T = 1.0;
    vec3 L = vec3(0.0);
    float front = 0.0;
    for (int z = 0; z < size.z; ++z) {
        vec4 medium = texelFetch(coefficients, ivec3(p, z), 0);
        float back = sliceDistance(float(z + 1) / float(size.z));
        float segment = exp(-medium.a * (back - front));
        L += T * (1.0 - segment) * medium.rgb;
        T *= segment;
        imageStore(integratedFog, ivec3(p, z), vec4(L, T));
        front = back;
    }
}
```

Each invocation owns one screen tile and walks its slices in order. `T` starts at one because the path has no air in it yet. `L` starts black. For a segment of length `d` with extinction `sigma`, the fraction transmitted is `exp(-sigma * d)`.

Try two slices that each transmit half the light. The near slice adds half its color. The far slice adds a quarter of its color because only half of its contribution survives the first slice. One quarter of the background remains. After either slice the output RGB is accumulated in-scattering and alpha is the remaining transmission.

## 5. Connect the dispatch dimensions

In `passes.json` place these operations immediately after the `translucent` marker and before `aerial`.

```json
[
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
    "when": "useVolume"
  },
  {
    "name": "integrate",
    "program": {
      "stages": {
        "compute": "integrate.comp"
      }
    },
    "work": [
      "w/64",
      "h/64"
    ],
    "when": "useVolume"
  }
]
```

An XY workgroup covers 8 × 8 **cells**. Each cell covers 8 × 8 **render pixels**. That is why the work expressions divide by 64. Only `inject` dispatches across 32 slices. Giving `integrate` the same Z count would cause 32 invocations to write each result.

## 6. Stop the integral at the visible surface

Open `aerial.comp`. Insert this include, declaration and function immediately before `void main()`.

```glsl
#include "volume.glsl"
layout(binding=55) uniform sampler3D fogVolume;

vec4 sampleFog(vec2 uv, float distanceToEye) {
    float slices = float(textureSize(fogVolume, 0).z);
    float end = sqrt(clamp(distanceToEye / fogLimit, 0.0, 1.0)) * slices;
    vec4 fog = textureLod(fogVolume, vec3(uv, (end - 0.5) / slices), 0.0);
    return mix(vec4(0.0, 0.0, 0.0, 1.0), fog, min(1.0, end * end));
}
```

The inverse of our squared distance map is a square root. We stored the integral at the **back edge** of each slice. Subtracting half a texel in slice units maps that edge to the texel center. Before the first edge we blend from clear air.

Inside the surface branch, keep the line that calculates `d`. Replace the old `float thickness` line with these three.

```glsl
        float localWeight = min(1.0, rain * fogSettings.x);
        float start = mix(5.0, fogLimit, localWeight);
        float thickness = 0.004 * mist * max(d - start, 0.0);
```

This moves the start of the old distance haze outward as the local volume takes over. At full weight it begins at 48 blocks. The transition between the two models is approximate. Insert the following just before `c += flash`, outside the surface branch so sky pixels also pass through the air.

```glsl
    if (fogSettings.y > 0.0) {
        float path = z > 0.0 ? length(kvViewPosition(uv, z) - kvOpticalOffset()) : fogLimit;
        vec4 fog = sampleFog(uv, path);
        c = fog.rgb + fog.a * c;
    }
```

A wall ten blocks away gets ten blocks of fog. A sky pixel receives the entire local column. Multiplying the background by transmission and then adding in-scattering preserves the distinction between the two.

![Wet paving and the distant horizon through the local fog volume.](../images/rain-mist.png)

## 7. Test the integral without judging the color grade

Set **Rain mist** to zero and then to 100 in a downpour. With the effect active, temporarily replace the last assignment in the new branch with `c = vec3(fog.a);`. Nearby surfaces should be light and distant objects dark. A dark halo around the nearest block often means the sample uses the wrong edge of a slice.

Restore the composition. Hold a torch in a dim area, then switch hands or put it away. Try a covered doorway with daylight outside. The sun test currently uses the same shadow map as the surface. Next we'll give that one visibility test a second implementation.

[Dynamic lights](../reference/world/lights.md) · [Images and dimensions](../reference/buffers/images.md) · [Compute dispatch](../reference/programs/compute.md)

[Download Afterglow 18](../downloads/afterglow-18.zip) · [Next → Optional ray queries](19-queries.md)
