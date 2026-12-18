# 16. Water that stays put

Wait for a puddle to form and then put a roof over it. In lesson 15 the puddle disappears the instant the roof goes up. The roof should stop new drops. The water already on the ground should take time to dry.

Continue in your editable pack, or extract [Afterglow 15](../downloads/afterglow-15.zip) and work inside `kavora/`. We'll save one amount per block. You can turn around, edit the roof and look back. The state will still belong to the same patch of ground as long as it remains in the local window.

## 1. Choose what a history pixel means

In lesson 9 a history pixel represented the surface visible at a screen coordinate. Here a pixel represents a **block in a section**. A single column can hold a floor, a balcony and a roof. Giving that column just one value would lose the distinction.

Append this entry to `images` in `resources.json`.

```json
{
  "images": [
    {
      "binding": 46,
      "format": "rg32ui",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 47,
      "size": [
        "64",
        "64",
        "worldPages"
      ],
      "sampler": "nearest",
      "previous": 48,
      "publish": "reservoir",
      "samplePrevious": true,
      "valid": "waterHistory"
    }
  ]
}
```

A 16 × 16 × 16 section contains 4,096 cells. A 64 × 64 slice has exactly that many texels. We allocate one slice per page. With the 6 × 4 × 6 window from `pack.json`, there are 144 pages. Each `rg32ui` texel uses eight bytes, so the two versions together contain 9 MiB of texels before any allocation overhead.

| Binding | Reader or writer | Meaning |
| --- | --- | --- |
| 46 | `soak.comp` writes | Amount for this frame |
| 47 | `rain.glsl` reads | The same amount later in this frame |
| 48 | `soak.comp` reads | The last published amount |

The first unsigned integer holds a state index plus one. Zero means empty. The second holds the bits of a float. Nearest sampling preserves the integer data. Averaging two state indices would produce an unrelated block.

## 2. Decide when old data can be trusted

In `frame.json` replace `state` and `sceneParameters` with the versions below and add `variables`. Keep `shared.wet`. It is a useful starting estimate for open ground entering the window.

```json
{
  "state": {
    "wet": "rain",
    "waterGeneration": "-1"
  },
  "variables": {
    "resumeWater": "waterHistory && !fresh && hasPrevious && prev.waterGeneration == worldGeneration"
  },
  "sceneParameters": [
    "wallSeconds",
    "rain",
    "daylight?max(.03,cos(sunAngle)*.76+.24):.33",
    "0"
  ]
}
```

`waterHistory` is supplied by the image. `prev.waterGeneration` is a value we save ourselves after a successful update. Together they answer two separate questions. Did a previous producer publish this resource? Does the data describe the same generation of world states? We also need a previous camera origin to check the overlap of the two windows.

We freed the last scene parameter because the opaque shader no longer decides how much water a tile holds. In `terrain.fsh` replace the assignment to `rainFace` inside `#ifndef TRANSPARENT` with this one.

```glsl
    rainFace = vec4(n * 0.5 + 0.5, 1.0);
```

## 3. Share one addressing function between reader and writer

Create `programs/address.glsl`.

```glsl
ivec3 waterAddress(ivec3 localCell) {
    int index = worldCellIndex(localCell);
    return ivec3(index & 63, (index >> 6) & 63, index >> 12);
}
```

`worldCellIndex` accounts for how the loader wraps the moving window. Its low twelve bits select a cell within a page. Use six bits for X and six for Y in our image. The remaining bits select a page. Both programs must use **exactly the same** conversion.

Why keep an overlap test as well? A ring of physical slots eventually wraps around. A newly arrived cell can inherit the address of a cell that just left. Even the material could match. The earlier window must actually have contained that world position.

## 4. Run one invocation for every cell

Create `programs/soak.comp`.

```glsl
#include "api/world.glsl"
#include "address.glsl"
layout(binding=46, rg32ui) uniform writeonly uimage3D waterNow;
layout(binding=48) uniform usampler3D waterThen;
layout(push_constant) uniform Continuity { int canResume; } pc;

void main() {
    ivec3 thread = ivec3(gl_GlobalInvocationID);
    int k = thread.x + thread.y * 64;
    ivec3 offset = ivec3(k & 15, k >> 8, (k >> 4) & 15);
    ivec3 cell = worldPagePosition(thread.z) * 16 + offset;
    ivec3 address = waterAddress(cell);
    uvec2 b = worldCell(cell);
    if (!worldResident(b) || stateHas(worldState(b), STATE_AIR | STATE_WATER | STATE_LAVA)) {
        imageStore(waterNow, address, uvec4(0u));
        return;
    }

    ivec2 roof = worldPrecipitation(cell.xz);
    bool openSky = roof.y == 1 && cell.y + 1 >= roof.x;
    float target = openSky ? rain : 0.0;
    float amount = openSky ? wet : 0.0;
    ivec3 oldCell = cell + (viewOrigin - previousViewOrigin);
    if (pc.canResume != 0 && worldContains(oldCell)) {
        uvec2 old = texelFetch(waterThen, address, 0).rg;
        if (old.x == worldState(b) + 1u) {
            float prior = uintBitsToFloat(old.y);
            float lifetime = target > prior ? 3.0 : 24.0;
            amount = mix(target, prior, exp2(-stepSeconds / lifetime));
        }
    }
    imageStore(waterNow, address, uvec4(worldState(b) + 1u, floatBitsToUint(amount), 0u, 0u));
}
```

The first lines unpack an invocation into X, Z, then Y within a section. `worldPagePosition` places that section in the current window. We clear slots for missing blocks, air and fluids so a later occupant cannot inherit them.

Follow one stone at local X 25. Suppose the current origin moved 16 blocks east since the previous frame. The same stone used to be at local X 41. That is why `oldCell` adds `viewOrigin - previousViewOrigin`. We use the old coordinate for the containment test. The wrapped physical address still refers to the same world cell in the overlap.

For an unchanged stone we decay towards the new target using the same half-lives as lesson 11. Under a new roof the target becomes zero. If the stone itself changed to a plank, the state check fails and we initialize its amount afresh. Removing and replacing the same state between updates is indistinguishable to this simple test.

## 5. Publish the update before lighting

In `passes.json` insert this operation between `palette` and `light`.

```json
{
  "name": "reservoir",
  "program": {
    "stages": {
      "compute": "soak.comp"
    }
  },
  "work": [
    "8",
    "8",
    "worldPages"
  ],
  "push": [
    {
      "type": "i32",
      "value": "resumeWater"
    }
  ],
  "store": {
    "waterGeneration": "worldGeneration"
  }
}
```

The pass name matches `publish` in `resources.json`. The 8 by 8 groups of 8 by 8 threads cover a slice exactly. Each Z group covers one page. The single `i32` in `push` matches `pc.canResume`. `store` records which generation the completed pass used.

We deliberately visit every page each frame, even if no block changed. The **amount** continues to change while the world stands still. This is a useful correctness baseline. An optimized version might track which pages are still drying.

## 6. Read the amount and check for fresh droplets separately

Replace `rain.glsl` with this version.

```glsl
#include "address.glsl"
layout(binding=47) uniform usampler3D reservoir;
layout(binding=41) uniform sampler2D basins;
layout(binding=43) uniform sampler2D rings;

vec2 tileUV(vec3 pos) {
    return (vec2(viewOrigin.xz & 15) + pos.xz) / 16.0;
}

vec3 poolNormal(vec3 pos, float distanceToEye) {
    if (rain <= 0.001) return vec3(0.0, 1.0, 0.0);
    ivec2 roof = worldPrecipitation(ivec2(floor(pos.xz)));
    if (roof.y != 1 || pos.y + 0.025 < float(roof.x)) return vec3(0.0, 1.0, 0.0);
    vec2 slope = textureLod(rings, tileUV(pos) * 2.0, 0.0).xy;
    float strength = rain * (1.0 - smoothstep(3.0, 14.0, distanceToEye));
    return normalize(vec3(slope.x * strength, 1.0, slope.y * strength));
}

vec2 wetSurface(vec3 pos, vec4 face) {
    float up = face.g * 2.0 - 1.0;
    if (up < 0.98 || outdoors == 0.0) return vec2(0.0);
    ivec3 g = ivec3(floor(pos - vec3(0.0, 0.02, 0.0)));
    uvec2 block = worldCell(g);
    if (!worldResident(block)) return vec2(0.0);
    uvec2 record = texelFetch(reservoir, waterAddress(g), 0).rg;
    if (record.x != worldState(block) + 1u) return vec2(0.0);
    float amount = uintBitsToFloat(record.y);
    if (amount < 0.001) return vec2(0.0);

    vec3 margin = min(pos, vec3(worldExtent) - pos);
    float damp = amount * smoothstep(0.0, 4.0, min(margin.x, min(margin.y, margin.z)));
    bool flatTop = abs(pos.y - float(g.y + 1)) < 0.025;
    bool solid = stateHas(worldState(block), STATE_SOLID_RENDER);
    float capacity = worldFaceAttribute(block, 1, KV_ATTR_POOL);
    float height = textureLod(basins, tileUV(pos), 0.0).r;
    float level = damp * (0.32 + 0.38 * capacity);
    float fill = smoothstep(height - 0.07, height + 0.07, level);
    return vec2(damp, flatTop && solid ? damp * capacity * fill : 0.0);
}
```

`wetSurface` reads the record and verifies the state. It no longer erases water just because the column is covered. `poolNormal` still asks whether rain can hit this spot right now. The moving rings should stop before the puddle is gone.

## 7. Try to break the history

Run these tests in order. They isolate different mistakes.

1. Cover part of the wet street while it rains. Ripples should stop under the roof. Observe the stain over the next half minute. If it disappears immediately, check `resumeWater` and the record comparison.
2. Look away and come back. The hidden floor should keep drying. If it freezes, check that `reservoir` runs regardless of which terrain faces are visible.
3. Walk across a section boundary with the street still in range. A sliding pattern suggests the reader and writer use different indices. A repeated stripe of old wetness suggests a missing containment check.
4. Leave the window entirely and return. Expect a fresh estimate. We have allocated a local history, with no disk persistence.

[Image history](../reference/buffers/history.md) · [Push constants](../reference/uniforms/push.md) · [World coordinates](../reference/world/world-data.md)

[Download Afterglow 16](../downloads/afterglow-16.zip) · [Next → Drawing the rain](17-precipitation.md)
