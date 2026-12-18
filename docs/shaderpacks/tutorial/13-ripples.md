# 13. Moving ripples

Look down at a floor made of a single material. The entire surface turns reflective at the same time. Real puddles start in low spots, and their edges remain still as drops strike the water. We'll make one image for the low spots and another for the moving ripples.

Continue in your editable pack, or extract [Afterglow 12](../downloads/afterglow-12.zip) and work inside `kavora/`. The trick is to let the two images follow different schedules, even though the same shader reads them.

## 1. Allocate two maps independently of the screen

Append the two entries below to `images` in `resources.json`. Leave the existing images intact.

```json
{
  "images": [
    {
      "binding": 40,
      "format": "r16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 41,
      "size": [
        "256",
        "256"
      ],
      "sampler": "periodic"
    },
    {
      "binding": 42,
      "format": "rg16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 43,
      "size": [
        "256",
        "256"
      ],
      "sampler": "periodic"
    }
  ]
}
```

The basin map needs one height per texel. A ring needs two slopes, one along X and one along Z. Those slopes can be negative, so we choose a floating-point format. Each map is square at every window size. Binding 40 writes the heights and 41 samples them. Likewise 42 writes the slopes and 43 samples them. There are two allocations here, even though we use four numbers.

`periodic` lets a texture coordinate run off one edge and continue on the opposite edge. It also lets a filtered sample near a seam reach the correct neighbors. We still have to make the contents agree across the seam.

## 2. Make the pattern repeat

Create `programs/tile.glsl`. Both compute programs will include this file.

```glsl
float randomCell(ivec2 p, int period) {
    uvec2 q = uvec2(p) & uint(period - 1);
    uint h = q.x * 1597334677u + q.y * 3812015801u;
    h = (h ^ (h >> 16u)) * 2246822519u;
    h = (h ^ (h >> 13u)) * 3266489917u;
    return float(h ^ (h >> 16u)) * (1.0 / 4294967296.0);
}
```

The first line of the function wraps the integer cell before hashing it. For a period of 16, cells −1 and 15 produce the same random value. The bit mask works because our periods are powers of two. If you experiment with a period of 12, replace that mask with a positive modulo operation.

Create `programs/basins.comp`. Fill it with the following.

```glsl
#include "tile.glsl"
layout(binding=40, r16f) uniform writeonly image2D basinMap;

float noiseAt(vec2 uv, int count) {
    vec2 p = uv * float(count);
    ivec2 cell = ivec2(floor(p));
    vec2 t = smoothstep(0.0, 1.0, fract(p));
    float a = randomCell(cell, count);
    float b = randomCell(cell + ivec2(1, 0), count);
    float c = randomCell(cell + ivec2(0, 1), count);
    float d = randomCell(cell + ivec2(1, 1), count);
    return mix(mix(a, b, t.x), mix(c, d, t.x), t.y);
}

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    vec2 uv = (vec2(p) + 0.5) / vec2(imageSize(basinMap));
    float h = 0.52 * noiseAt(uv, 4) + 0.32 * noiseAt(uv, 16)
            + 0.12 * noiseAt(uv, 32) + 0.04 * noiseAt(uv, 64);
    imageStore(basinMap, p, vec4(h, 0.0, 0.0, 1.0));
}
```

Each invocation writes a height at a texel center. `noiseAt` chooses a random height at four corners, then interpolates in two directions. The first term in `h` sets the broad shapes of puddles. The last term breaks up their edges. Their weights add up to one, which will make a water level between zero and one useful.

## 3. Draw a moving ring as a pair of slopes

Create `programs/drops.comp` beside the first program.

```glsl
#include "tile.glsl"
layout(binding=42, rg16f) uniform writeonly image2D slopes;
void main() {
    ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
    vec2 grid = (vec2(pixel) + 0.5) * 16.0 / vec2(imageSize(slopes));
    vec2 slope = vec2(0.0);
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            ivec2 cell = ivec2(floor(grid)) + ivec2(x, y);
            float seed = randomCell(cell, 16);
            vec2 center = vec2(cell) + fract(vec2(37.0, 17.0) * seed);
            float age = fract(clockSeconds * (1.0 + step(0.5, seed)) + seed);
            vec2 delta = grid - center;
            float radius = length(delta);
            float s = (radius - age * 0.8) * 8.0;
            float envelope = smoothstep(0.0, 0.1, age) * (1.0 - age);
            float ring = s * exp(-s * s) * envelope;
            slope += ring * delta / max(radius, 0.01);
        }
    }
    imageStore(slopes, pixel, vec4(slope * 0.18, 0.0, 0.0));
}
```

Picture a cross-section of one ring. At its centerline the slope is zero. Just inside it the surface tilts one way, then outside it tilts the other way. `s * exp(-s * s)` has exactly those signs. Multiplying by the direction from the drop turns the profile into two components. They add naturally when two rings overlap.

The nested loop visits neighboring cells because a ring can cross a cell boundary. The age repeats once or twice per second with a different starting phase in each cell. Both rates make whole cycles over the 120-second wrap of `clockSeconds` in `frame.json`. The envelope suppresses the jump when a ring restarts.

## 4. Schedule each producer before its reader

In `passes.json` find the object named `light`. Insert these two objects just before it, after `models`. The array brackets here show the order of the new entries. Keep a single outer array in the file.

```json
[
  {
    "name": "basins",
    "program": {
      "stages": {
        "compute": "basins.comp"
      }
    },
    "work": [
      "256/8",
      "256/8"
    ],
    "once": true
  },
  {
    "name": "drops",
    "program": {
      "stages": {
        "compute": "drops.comp"
      }
    },
    "work": [
      "256/8",
      "256/8"
    ],
    "when": "rain > 0.001"
  }
]
```

A workgroup covers 8 by 8 texels, as declared in `common.glsl`. Here the two integer dimensions divide evenly. If you change the texture size, update the work expressions and add bounds checks when a final group can extend beyond the image.

`once` keeps the same basin map for subsequent frames of this allocation. `when` skips the animated map during dry weather. Skipping a pass does **not** clear its target. A later reader has to know when the slopes should be ignored.

## 5. Anchor both maps to blocks

Replace `rain.glsl` with this version. It adds two samplers above `wetSurface` and changes how that function calculates standing water.

```glsl
layout(binding=41) uniform sampler2D basins;
layout(binding=43) uniform sampler2D rings;

vec2 tileUV(vec3 pos) {
    return (vec2(viewOrigin.xz & 15) + pos.xz) / 16.0;
}

vec3 poolNormal(vec3 pos, float distanceToEye) {
    if (rain <= 0.001) return vec3(0.0, 1.0, 0.0);
    vec2 slope = textureLod(rings, tileUV(pos) * 2.0, 0.0).xy;
    float strength = rain * (1.0 - smoothstep(3.0, 14.0, distanceToEye));
    return normalize(vec3(slope.x * strength, 1.0, slope.y * strength));
}

vec2 wetSurface(vec3 pos, vec4 face) {
    float up = face.g * 2.0 - 1.0;
    if (up < 0.98 || face.a <= 0.0 || outdoors == 0.0) return vec2(0.0);
    ivec3 g = ivec3(floor(pos - vec3(0.0, 0.02, 0.0)));
    uvec2 block = worldCell(g);
    if (!worldResident(block)) return vec2(0.0);
    ivec2 column = worldPrecipitation(g.xz);
    if (column.y != 1 || g.y + 1 < column.x) return vec2(0.0);

    vec3 margin = min(pos, vec3(worldExtent) - pos);
    float damp = face.a * smoothstep(0.0, 4.0, min(margin.x, min(margin.y, margin.z)));
    bool flatTop = abs(pos.y - float(g.y + 1)) < 0.025;
    bool solid = stateHas(worldState(block), STATE_SOLID_RENDER);
    float capacity = worldFaceAttribute(block, 1, KV_ATTR_POOL);
    float height = textureLod(basins, tileUV(pos), 0.0).r;
    float level = damp * (0.32 + 0.38 * capacity);
    float fill = smoothstep(height - 0.07, height + 0.07, level);
    return vec2(damp, flatTop && solid ? damp * capacity * fill : 0.0);
}
```

`pos` is relative to the current world window. When the window shifts, `pos` changes even if the stone does not. Restoring the low four bits of `viewOrigin` aligns the pattern to absolute blocks without adding a very large world coordinate to a small float. One height tile spans 16 blocks. The slopes repeat twice in that distance.

Read the end of `wetSurface` from the bottom up. A pixel reflects when the water level rises above the basin height. The narrow `smoothstep` interval softens the shoreline. The dark stain remains independent. Notice the first line in `poolNormal`. Its dry branch matches the condition on `drops`.

## 6. Let the normal steer the reflection

In `light.comp` replace the four lines starting at `float edge` from lesson 12 with this block, keeping the closing brace for the surrounding surface test.

```glsl
            if (film.y > 0.0) {
                vec3 normal = poolNormal(pos, length(relative - kvOpticalOffset()));
                vec3 ray = kvViewRay(uv);
                float edge = 1.0 - clamp(-dot(ray, normal), 0.0, 1.0);
                float fresnel = 0.02 + 0.98 * pow(edge, 5.0);
                vec3 r = reflect(ray, normal);
                vec3 skyLight = mix(vec3(0.53, 0.64, 0.78), vec3(0.09, 0.2, 0.4), sqrt(max(0.0, r.y)));
                skyLight *= 0.36 + 0.64 * max(0.0, sunXY.y);
                c = encode(mix(linearize(c), skyLight, film.y * fresnel));
            }
```

A constant sky would hide most of the motion. The new sky changes color with elevation, so an upward tilt samples a different blue. The slope fades with distance to keep rings smaller than a pixel from sparkling.

## 7. Check the two maps separately

In heavy rain, walk through the street and step back. The edges of the puddles should stay on the same stones. To examine their shape, temporarily set `c = vec3(film.y);` just after the new block. If you see a grid seam every 16 blocks, check both the wrapping in `randomCell` and the sampler in JSON.

Restore the color and try `c = normal * 0.5 + 0.5;` inside the new block after the last mix. Walk close to a puddle. You should see moving rings over a pale green field. Stop the rain. The ripples should settle while the basin still holds water. Restore the reflection before continuing.

[Image sizes and sampling](../reference/buffers/images.md) · [Conditions and execution](../reference/programs/control.md)

[Download Afterglow 13](../downloads/afterglow-13.zip) · [Next → Screen reflections](14-reflections.md)
