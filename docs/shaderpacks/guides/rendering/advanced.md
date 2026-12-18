# LabPBR and secondary visibility

A stone face can look right in the main view and wrong in a reflection. The two shaders must agree about which texture a UV belongs to, which companion maps exist and how a missing texel is interpreted.

## Sample a material in a scene fragment

For a terrain fragment with the game's `u_BlockTex` sampler, add the following near the declarations. In `scene.json` put conditional `lab:true` attachments after ordinary targets. Keep the base variant able to render without these textures.

```glsl
#ifdef LAB_PBR
uniform sampler2D u_LabIndex;
#define LAB_ATLAS u_BlockTex
#include "api/lab_sample.glsl"
#endif
```

In `main`, compute gradients before divergent control flow. Here `uv` is a writable atlas coordinate, `n` the geometric normal and `p` the eye-relative position. Use the updated coordinate for the base texture.

```glsl
// Derivatives must be available to neighboring fragments.
vec2 du=dFdx(uv), dv=dFdy(uv);
vec3 dx=dFdx(p), dy=dFdy(p);
LabSample m=sampleLab(uv,du,dv,n,p,dx,dy);
vec4 albedo=textureGrad(u_BlockTex,uv,du,dv);
if ((m.flags&1u)!=0u) n=m.normal;
uint alpha=uint(round(m.spec.a*255.));
float emissive=((m.flags&2u)!=0u && alpha<255u) ? float(alpha)/254. : 0.;
```

The normal texture packs tangent XY, occlusion and height. Preserve mirrored UV orientation in the tangent frame. A ray hit has no screen derivatives. Supply an estimated footprint and define `LAB_RAY` before the include to skip screen parallax.

| Specular byte | Interpretation |
| --- | --- |
| R | Perceptual smoothness. Convert once for your BRDF |
| G | 0–229 for dielectric reflectance, 230–237 for preset metals. Treat categories discretely |
| B | 0–64 for porosity, 65–255 for subsurface response |
| A | 0–254 for emission strength. **255 means no emission** |

The emission test above checks both map availability and the sentinel. To investigate a glowing ore, visualize bit 1 of `flags` and then the integer alpha, separately from any block emission rule. See [the full material sampling header](../../../../src/main/resources/voxel/api/lab_sample.glsl).

## Test terrain cutouts in a ray query

Declare `ray.scene`, `ray.sections`, `frame.camera` and `game.blocks` imports. Add a device alias named `canTrace` to the frame file. Include the camera block before the geometry header. The following graph fragment builds once per eligible frame and chooses a consumer according to the actual build result.

In the frame file, merge this object at the top level.

```json
{
  "device": {
    "canTrace": "vulkan.rayQuery"
  }
}
```

```json
[
  {
    "name": "build",
    "kind": "acceleration",
    "captureWhen": "canTrace&&daylight",
    "when": "trace",
    "triangles": {
      "ranges": [
        {
          "layer": "solid",
          "mode": "opaque"
        },
        {
          "layer": "cutout",
          "mode": "candidate"
        },
        {
          "layer": "translucent",
          "tags": [
            4,
            5
          ],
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
    "name": "query",
    "when": "rays",
    "requires": [
      "vulkan.rayQuery"
    ],
    "extensions": [
      "GL_EXT_ray_query",
      "GL_EXT_buffer_reference2"
    ],
    "program": {
      "stages": {
        "compute": "query.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  },
  {
    "name": "fallback",
    "when": "!rays",
    "program": {
      "stages": {
        "compute": "fallback.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  }
]
```

The example tests cutout candidates against the atlas. The input `p` is relative to the near window. Normalize `dir` and pass a positive limit in blocks.

```glsl
#include "api/geometry.glsl"
layout(binding=KV_INPUT_GAME_BLOCKS) uniform sampler2D atlas;
bool blocked(vec3 p,vec3 dir,float limit) {
    rayQueryEXT q;
    vec3 origin=p+vec3(viewOrigin-rays.anchor.xyz);
    rayQueryInitializeEXT(q,rayScene,gl_RayFlagsNoneEXT,255u,origin,.002,dir,limit);
    while (rayQueryProceedEXT(q)) {
        RayFace f=rayFace(rayQueryGetIntersectionInstanceCustomIndexEXT(q,false),
                          rayQueryGetIntersectionGeometryIndexEXT(q,false),
                          rayQueryGetIntersectionPrimitiveIndexEXT(q,false));
        vec2 uv=rayUv(f,rayQueryGetIntersectionBarycentricsEXT(q,false));
        if (textureLod(atlas,uv,0.).a>.5) rayQueryConfirmIntersectionEXT(q);
    }
    return rayQueryGetIntersectionTypeEXT(q,true)!=gl_RayQueryCommittedIntersectionNoneEXT;
}
```

Candidate order is unspecified. Confirm only intersections that meet your surface policy. The example uses one cutoff for clarity. More detailed materials may require an individual threshold, a larger ray footprint or colored transmission. `payload:"candidates"` only permits access to candidate payloads. Choose `all` if the shader needs committed opaque surface data too.

Read [the renderer's shadow query](../../../../packs/kavora-voxel/programs/ray_sun.glsl) for a larger example. Outside acceleration coverage, select another representation using `meshPresent` and the available world data.

## Supply custom primitives

Use a `primitives` source in place of `triangles` on the acceleration operation. For example, the configuration below describes a tightly packed array. A preceding compute pass has to fill it. Three XYZ float positions occupy 36 bytes. For `aabbs` use min and max XYZ, 24 bytes. Use a float array to avoid the padding of `vec3[]`. Your pack owns the coordinate system. For procedural AABB candidates report an actual intersection with `rayQueryGenerateIntersectionEXT`.

Put the following member on the build operation.

```json
{
  "primitives": {
    "binding": 20,
    "type": "triangles",
    "count": "actorTriangles",
    "opaque": false
  }
}
```

## Matrix batches

Use a batch when the algorithm needs a fixed multi-kernel plan on `compute.matrixBatch` hardware. Declare `resources.batch` with the program, input and arena bindings, activation expression and named spaces. Each space has a two-dimensional size, integer mode and clear condition. Give producers, the batch operation and consumers the same `workspace`.

A batch program describes the data prefix, variables, arena and input byte counts, kernels and commands. Each kernel declares the two storage buffers directly. It runs without the graph prelude. A command selects a zero-based kernel, three positive group counts and exactly 16 signed push values. For matrix kernels with nonzero channels the specialization IDs 0 to 4 are lanes, M, N, K and channels. See [batch fields](../../reference/fields.md), [resource declarations](../../../../packs/kavora-voxel/graph/resources.json) and [operations](../../../../packs/kavora-voxel/graph/passes.json).
