# 17. Drawing the rain

Watch a single streak of rain against the gold wall. It should fall in front of the wall, disappear behind the roof edge and stop at the ground. We can do this without tracing the path of each drop. The game already knows the vertical interval available for precipitation in each nearby column.

Continue in your editable pack, or extract [Afterglow 16](../downloads/afterglow-16.zip) and work inside `kavora/`. This lesson connects three programs. Compute writes a buffer. A vertex shader reads it as an instance stream. A fragment shader tests the main depth and blends the drops into their own layer.

## 1. Take responsibility for exactly one game effect

Open `pack.json` and replace `host` with this object. Keep the hand entry from lesson 10.

```json
{
  "host": {
    "owns": [
      "layer.hand",
      "weather.precipitation"
    ]
  }
}
```

`weather.precipitation` hands the drawing of falling rain and snow to the pack. Ground splash particles are a separate effect. Keep those for now. If you reload before finishing the lesson, you should see a wet floor and no ordinary falling rain.

We used `world.precipitation` to find shelter. Here we need `scene.precipitation`. The first answers a question about a chosen cell. The second supplies the current set of columns the game wants to draw, including rain and snow ranges. Keep both imports.

## 2. Reserve the stream and the layer

In `resources.json` merge the new import, append the buffer after 45 and append the image after 46.

```json
{
  "imports": {
    "columns": {
      "source": "scene.precipitation",
      "binding": 49
    }
  },
  "buffers": [
    {
      "binding": 50,
      "bytes": "max(1,weatherColumns)*8*32",
      "vertex": true
    }
  ],
  "images": [
    {
      "binding": 51,
      "format": "rgba16f",
      "usage": [
        "color",
        "sampled"
      ]
    }
  ]
}
```

`vertex: true` lets the graphics operation consume this storage buffer as a vertex stream. We will generate eight instances per column. Each instance occupies 32 bytes. The allocation stays legal even if there are no columns. The actual draw count still uses the real number.

| Bytes in one instance | GLSL field | Contents |
| --- | --- | --- |
| 0–15 | `center` | Camera-relative XYZ, opacity |
| 16–31 | `dimensions` | Half width, half height, snow flag, reserved |

The color target needs `color` for the draw and `sampled` for composition. Its size follows the render view, the same grid used by the depth image.

## 3. Generate eight stable instances per column

Create `programs/seeds.comp` with this code.

```glsl
#include "api/weather.glsl"
struct Drop { vec4 center; vec4 dimensions; };
layout(std430, binding=50) writeonly buffer Generated { Drop seeds[]; };

float hash(uint i) {
    i = (i ^ (i >> 16u)) * 2246822519u;
    i = (i ^ (i >> 13u)) * 3266489917u;
    return float(i ^ (i >> 16u)) * (1.0 / 4294967296.0);
}

void main() {
    uint i = gl_WorkGroupID.x * 64u + gl_LocalInvocationIndex;
    if (i >= rainCount + snowCount) return;
    WeatherColumn c = columns[i];
    bool snow = i >= rainCount;
    float height = float(c.top - c.bottom);
    vec3 corner = vec3(ivec3(c.xz.x, c.bottom, c.xz.y) - viewOrigin) - viewEye;
    float lengthY = snow ? 0.018 : 0.145;
    for (uint j = 0u; j < 8u; ++j) {
        uint id = uint(c.xz.x) * 1664525u ^ uint(c.xz.y) * 1013904223u ^ (j * 747796405u);
        float time = clockSeconds * (snow ? 0.125 : 0.875);
        float phase = fract(hash(id + 1u) - time);
        vec3 offset = vec3(hash(id), phase * height, hash(id + 2u));
        if (snow) offset.x += 0.17 * sin(6.283185 * phase);
        vec3 relative = corner + offset;
        float fade = 1.0 - smoothstep(0.6, 1.0, length(relative.xz) / float(max(weatherRadius, 1)));
        fade *= smoothstep(0.3, 1.0, length(relative));
        float extent = max(0.0, min(lengthY, min(offset.y, height - offset.y)));
        float opacity = weatherIntensity * fade * (snow ? 0.65 : 0.24);
        seeds[i * 8u + j] = Drop(vec4(relative, opacity),
            vec4(snow ? 0.018 : 0.006, extent, snow ? 1.0 : 0.0, 0.0));
    }
}
```

`api/weather.glsl` declares the input and its counts. Rain comes first in the list. The shader determines which kind of particle to generate by comparing the index to `rainCount`. It subtracts the integer origin **before** converting the coordinates to floats, then subtracts `viewEye` to reach camera-relative space.

The random seed depends on the world column and the drop number. If the game changes the order of columns, a particular column still gets the same drops. `phase` decreases over time. At the top and bottom boundaries `extent` shrinks the streak so it finishes within the available interval. Snow falls more slowly and drifts sideways.

## 4. Expand one instance into a strip

Create `programs/fall.vert`.

```glsl
layout(std140, binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
layout(location=0) in vec4 center;
layout(location=1) in vec4 dimensions;
layout(location=0) out vec2 local;
layout(location=1) flat out vec2 strength;

void main() {
    local = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1) * 2.0 - 1.0;
    vec3 right = transpose(mat3(viewRotation)) * vec3(1.0, 0.0, 0.0);
    vec3 vertical = mix(vec3(0.09, 1.0, 0.0),
                        transpose(mat3(viewRotation)) * vec3(0.0, 1.0, 0.0), dimensions.z);
    vec3 offset = right * local.x * dimensions.x + vertical * local.y * dimensions.y;
    gl_Position = vp * vec4(center.xyz + offset, 1.0);
    strength = vec2(center.w, dimensions.z);
}
```

A strip uses vertex indices 0 through 3. Their low bits give the four pairs (−1, −1), (1, −1), (−1, 1), (1, 1). The stream advances only when the instance changes, so all four corners see the same center and dimensions. Rain uses a near-vertical world direction. A flake faces the camera in both axes.

This is a graph graphics shader. It declares its own camera block and has no compute workgroup layout. Importing `common.glsl` here would also import the compute declaration.

Create `programs/fall.frag` in the same folder.

```glsl
layout(binding=KV_BIND_DEPTH) uniform sampler2D mainDepth;
layout(location=0) in vec2 local;
layout(location=1) flat in vec2 strength;
layout(location=0) out vec4 color;

void main() {
    float z = texelFetch(mainDepth, ivec2(gl_FragCoord.xy), 0).r;
    if (gl_FragCoord.z <= z) discard;
    float alpha = strength.x * (1.0 - smoothstep(0.18, 1.0, dot(local, local)));
    vec3 tint = mix(vec3(0.42, 0.55, 0.72), vec3(0.92, 0.96, 1.0), strength.y);
    color = vec4(tint * alpha, alpha);
}
```

With reversed depth, a larger value is closer. If the drop is farther away than the stored surface, discard the fragment. The smooth edge makes a stretched ellipse, then we multiply RGB by opacity once. This is the representation expected by the blend state in the next step.

## 5. Match the stream to the vertex shader

In `passes.json` insert these two operations after `aerial` and before `scatter`.

```json
[
  {
    "name": "seeds",
    "program": {
      "stages": {
        "compute": "seeds.comp"
      }
    },
    "work": [
      "weatherColumns/64"
    ]
  },
  {
    "name": "fall",
    "program": {
      "stages": {
        "vertex": "fall.vert",
        "fragment": "fall.frag"
      },
      "graphics": {
        "topology": "triangleStrip",
        "colors": [
          {
            "target": 51,
            "load": "clear",
            "clear": [
              0,
              0,
              0,
              0
            ],
            "blend": "premultiplied"
          }
        ],
        "streams": [
          {
            "buffer": 50,
            "stride": 32,
            "offset": 0,
            "rate": "instance",
            "attributes": [
              {
                "location": 0,
                "offset": 0,
                "format": "float4"
              },
              {
                "location": 1,
                "offset": 16,
                "format": "float4"
              }
            ]
          }
        ]
      }
    },
    "work": [
      "4",
      "weatherColumns*8"
    ]
  }
]
```

Read the two `work` arrays carefully. The first counts workgroups, with 64 threads per group. The second counts **vertices per instance and instances**. In `streams` the stride matches the entire `Drop` record, while offsets 0 and 16 select the fields. A rate of `instance` is essential.

The target starts with transparent black. Premultiplied blending combines overlapping streaks. Clear the layer even when there are no visible drops. Otherwise the last rainy frame can remain over a clear sky.

## 6. Put the layer over the world

In `combine.comp` add the following declaration before `main`.

```glsl
layout(binding=51) uniform sampler2D weatherLayer;
```

After adding the beam term and before the final `imageStore`, insert these lines.

```glsl
    vec4 layer = texelFetch(weatherLayer, p, 0);
    c = layer.rgb + c * (1.0 - layer.a);
```

The RGB channels already include the opacity. Multiplying them by alpha a second time makes faint drops nearly invisible. This order places precipitation over the hazy scene and under the hand. The layer has no individual fog depth yet, so the range fade in `seeds.comp` does some of the work.

![Fine rain streaks in front of the test walls. The larger blue splashes still come from the game.](../images/rain-streaks.png)

## 7. Test depth, motion and clear weather

Walk beneath the roof and look outward. The near edge should cut off drops that pass behind it. If rain shows through solid stone, check the comparison and the size of target 51. If a streak stretches across the entire screen, inspect the 32-byte stride and the rate before tuning the dimensions.

Turn around quickly. Drops should stay with their columns. Run `/weather clear` and wait for the intensity to reach zero. The image should clear completely. For a separate snow test, visit a snowy biome during precipitation and examine the smaller, slower flakes.

[Host effects](../reference/pack/effects.md) · [Graphics state and streams](../reference/programs/graphics.md) · [Storage buffers](../reference/buffers/assets.md)

[Download Afterglow 17](../downloads/afterglow-17.zip) · [Next → Light in the mist](18-volume.md)
