# 22. Resource pack materials

Try a resource pack that gives stone a deeply grooved normal map. A groove should bend a reflected line. It should have no say in whether this tile has a roof. We'll keep two normals, one for geometry and one for the appearance of a material.

Continue in your editable pack, or extract [Afterglow 21](../downloads/afterglow-21.zip) and work inside `kavora/`. You can use ordinary Minecraft textures for the fallback test. To see the extra detail, enable a resource pack with LabPBR normal or specular maps for a block in your street. Pick a material you can identify and place several copies beside an unmapped block.

## 1. Make a scene output optional

In `scene.json` add `mapped` to `attachments` and append it to the **end** of `programs.opaque.targets`. Keep the translucent program unchanged. Compare the complete file.

```json
{
  "surfaces": "surfaces.json",
  "attachments": {
    "surface": {
      "format": "rgba8"
    },
    "rainFace": {
      "format": "rgba8"
    },
    "mapped": {
      "format": "rgba8",
      "lab": true
    }
  },
  "programs": {
    "opaque": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "targets": [
        "surface",
        "rainFace",
        "mapped"
      ]
    },
    "translucent": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "samplers": {
        "litGround": {
          "binding": 10,
          "after": "light"
        }
      }
    }
  }
}
```

`lab: true` makes this attachment conditional on the LabPBR variant. Its position at the end keeps `surface` and `rainFace` at their existing locations in either variant. The mapped target will use four normalized channels.

| Channel | Value stored by terrain | Why we need it later |
| --- | --- | --- |
| R, G | Signed shading normal X and Z, remapped to 0–1 | Perturb a reflection on a nearly horizontal top |
| B | Specular map red channel | Estimate the strength of a smooth reflection |
| A | Availability flags divided by 255 | Distinguish missing maps from real zero samples |

This layout is designed for a puddle. A general material shader would also need a way to recover the full shading normal on arbitrary faces.

## 2. Sample the atlas during the terrain draw

Open `terrain.fsh`. In the opaque branch, immediately below the output declaration for `surface` and before the `#endif` for `TRANSPARENT`, add the following guarded declarations.

```glsl
#ifdef LAB_PBR
uniform sampler2D u_LabIndex;
#define LAB_ATLAS u_BlockTex
#include "api/lab_sample.glsl"
layout(location=3) out vec4 mapped;
#endif
```

`u_LabIndex` is supplied for the LabPBR variant. `LAB_ATLAS` tells the helper which block atlas is already bound. The helper supplies the material lookup, so you can use the original atlas coordinates without assuming a particular asset resolution or hard-coding a sprite grid.

Replace the start of `main` through the old diffuse sample with this code. Stop at the existing `#ifdef CUTOUT` and keep that test and the rest of the program.

```glsl
void main() {
    vec2 coord = uv;
    vec2 du = dFdx(uv), dv = dFdy(uv);
#ifndef TRANSPARENT
    vec3 area = cross(dFdx(relativePosition), dFdy(relativePosition));
    vec3 n = area * inversesqrt(max(dot(area, area), 1e-24));
    if (dot(n, relativePosition) > 0.0) n = -n;
    rainFace = vec4(n * 0.5 + 0.5, 1.0);
#ifdef LAB_PBR
    LabSample m = sampleLab(coord, du, dv, n, relativePosition,
                            dFdx(relativePosition), dFdy(relativePosition));
    vec3 shading = (m.flags & 1u) != 0u ? m.normal : n;
    float polish = (m.flags & 2u) != 0u ? m.spec.r : 0.5;
    // Geometry normal remains in rainFace. A pore must not tilt the whole block.
    mapped = vec4(shading.xz * 0.5 + 0.5, polish, float(m.flags) / 255.0);
#endif
#endif
    vec4 t = textureGrad(u_BlockTex, coord, du, dv) * tint;
```

Walk through the order of operations. Capture UV derivatives while neighboring fragments still exist. Compute the geometric normal from the actual triangle and keep it in `rainFace`. Pass the same derivatives and relative position to `sampleLab`. Finally use `textureGrad` to sample the diffuse atlas with the matching UV gradients. A cutout discard still removes all outputs for that fragment.

The two low bits of `m.flags` tell us which maps this **particular** material provides. A map can be present with a red channel of zero. A threshold on its sampled color would incorrectly classify that valid sample as missing.

## 3. Expose the target to the lighting pass

In `resources.json` merge this import.

```json
{
  "imports": {
    "maps": {
      "source": "attachment.mapped",
      "binding": 62,
      "missing": "zero",
      "valid": "mapsReady"
    }
  }
}
```

In `frame.json` the last reserved entry in the group at indices 20–23 becomes `lab && mapsReady`. Here is the group after the edit.

```json
[
  "hasRainFace",
  "meterReady && !fresh && hasPrevious",
  "adapt/100",
  "lab && mapsReady"
]
```

In `common.glsl` rename `spareC` to `haveMaps` so the line reads as follows.

```glsl
    float faceReady, hasMeter, adaptation, haveMaps;
```

This gives us three levels of availability. The renderer can have LabPBR enabled. The scene can have produced the attachment this frame. Finally the specific block may have only one of the two maps. We check these at the corresponding points.

## 4. Change the normal just before reflection

In `light.comp` add a declaration below the `faceData` sampler.

```glsl
layout(binding=KV_BIND_MAPS) uniform sampler2D mappedSurface;
```

Inside the `film.y` branch insert this code immediately after `vec3 normal = poolNormal(...)` and before `vec3 ray = kvViewRay(uv);`.

```glsl
                if (haveMaps > 0.0) {
                    vec4 m = texelFetch(mappedSurface, p, 0);
                    uint flags = uint(round(m.a * 255.0));
                    if ((flags & 1u) != 0u) {
                        vec2 slope = (m.xy * 2.0 - 1.0) * (1.0 - film.y) * 0.25;
                        normal = normalize(normal + vec3(slope.x, 0.0, slope.y));
                    }
                    if ((flags & 2u) != 0u) film.y *= mix(0.65, 1.0, m.z);
                }
```

The strongest surface relief appears where the film is thin. As the puddle fills, the water smooths over more of the surface. We scale the standing water weight by a bounded estimate of smoothness. This demonstration uses only normals and smoothness. It leaves metals, emissive intensity, height and absorption for a more complete lighting model.

## 5. Diagnose the four combinations

To check the flags without waiting for rain, put this temporary block inside the terrain branch of `light.comp` **after** the wet branch, just before the brace that closes `if (surface.a>.5)`.

```glsl
if (haveMaps > 0.0) {
    uint mask = uint(round(texelFetch(mappedSurface, p, 0).a * 255.0));
    c = vec3(float(mask & 1u), float((mask >> 1u) & 1u), 0.0);
} else {
    c = vec3(0.0, 0.0, 1.0);
}
```

| Color before post-processing | Interpretation |
| --- | --- |
| Blue | This frame has no usable mapped attachment. |
| Black | The attachment exists, but this material has neither map. |
| Red | Normal map only. |
| Green | Specular map only. |
| Yellow | Both maps. |

Remove the diagnostic. Enable and disable the resource pack while looking across polished blocks. The **edge** of a puddle should follow the same basin on the same tile. The reflected line inside that edge can change. If a groove cuts holes in the puddle, check that `rainFace` still uses the geometric normal.

For a deeper treatment see [LabPBR channels and emission](../guides/rendering/advanced.md) and [scene output variants](../reference/buffers/attachments.md).

[Download Afterglow 22](../downloads/afterglow-22.zip) · [Next → Quality presets](23-profiles.md)
