# Optional GPU features

**Location**  `frame.device` assigns aliases for expressions. `requires` on an operation names capabilities directly.\
**Full list**  [Device properties and runtime facts](../endpoints.md)

## Ask what the device can do

```json
{
  "device": {
    "canTrace": "vulkan.rayQuery",
    "maxRange": "limits.storageRange"
  }
}
```

`canTrace` can now participate in early expressions. `maxRange` is a size in bytes. Unknown device paths evaluate to zero, so a typo can look like a missing feature. Device support alone says nothing about the player's choice or whether this frame's data is ready.

## Select a path

A pack using indexed model textures can call the helpers in [model_textures.glsl](../../../../src/main/resources/voxel/api/model_textures.glsl) with a fallback. For a shader requiring an extension, declare both the capability and the GLSL extension. The following pair assumes an earlier acceleration build and a `ray.scene` import.

```json
[
  {
    "name": "traceVisibility",
    "requires": [
      "vulkan.rayQuery"
    ],
    "when": "rays",
    "extensions": [
      "GL_EXT_ray_query"
    ],
    "program": {
      "stages": {
        "compute": "trace.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  },
  {
    "name": "sampleVisibility",
    "when": "!rays",
    "program": {
      "stages": {
        "compute": "shadow.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  }
]
```

`trace` means capture was requested and allowed. `rays` means a build is ready after the acceleration operation. Both branches must produce the image the next pass expects. Keep any ray-only declarations out of the fallback shader. See [the build example](../../guides/rendering/advanced.md).

## Other capabilities

`vulkan.independentBlend` matters when color attachments use different masks or blends. `vulkan.indexedTextures` concerns model texture handles. `compute.matrixBatch` gates matrix batches and `matrix` reports the current batch. `present.inputs` permits [presentation inputs](../output/reconstruction.md). `exports` tells you whether to write them on this frame.

Use `limits.samplers`, `limits.storageRange`, `limits.storageAlignment`, `limits.pushDescriptors` and `limits.allocation` when planning resource sizes. Check the units in the [field index](../endpoints.md).
