# Motion and reconstruction

A simple pack can stop at [final color](presentation.md). To support frame generation, export depth and motion together. To let an external provider replace the pack's temporal resolve, add the HDR and reactive images and name the resolve operation.

## Imports for external reconstruction

```json
{
  "imports": {
    "hdr": {
      "binding": 7,
      "source": "present.hdr"
    },
    "velocity": {
      "binding": 8,
      "source": "present.motion"
    },
    "frameDepth": {
      "binding": 9,
      "source": "present.depth"
    },
    "reactive": {
      "binding": 10,
      "source": "present.reactive"
    }
  }
}
```

These are writable loader resources at render resolution. In the exporting compute program include [api/temporal.glsl](../../../../src/main/resources/voxel/api/temporal.glsl). It declares the images and handles orientation. Provide a requirement for `present.inputs` and `"when":"exports"` on the export pass. Schedule it **before** the resolve.

A complete export operation in the graph looks like this.

```json
{
  "name": "export",
  "program": {
    "stages": {
      "compute": "export.comp"
    }
  },
  "work": [
    "w/8",
    "h/8"
  ],
  "when": "exports",
  "requires": [
    "present.inputs"
  ]
}
```

## Motion of a stationary world surface

Use the [camera block](../uniforms/camera.md) and a bounds-checked render pixel `p`. Depth `z` is reversed, with sky at zero.

```glsl
vec2 uv = (vec2(p) + 0.5) / vec2(viewSize);
vec4 q = inverseVP * vec4(uv * 2.0 - 1.0, z, 1.0);
vec4 prev = previousVP * vec4(q.xyz + viewDelta * q.w, q.w);
vec2 old = prev.xy / max(prev.w, 1e-6) * 0.5 + 0.5;
vec2 motion = (old - uv) * vec2(viewSize)
            + jitterPixels.zw - jitterPixels.xy;
bool valid = previousFrameAvailable != 0 && prev.w > 0.0 &&
             all(greaterThanEqual(old, vec2(0))) && all(lessThan(old, vec2(1)));
```

The result is **previous minus current**, in unjittered render pixels. A stationary image with changing jitter should have almost zero motion. A moving entity needs its previous deformed position. Water may need motion of a reflected feature. Mark unreconstructable samples as invalid or reactive.

## Write input data

```glsl
kvStoreFrame(p, linearRGB, z, motion, reactivity, valid);
```

Supply scene-linear, unexposed HDR before bloom, tone mapping, the hand and HUD. Reactivity runs from 0 to 1. The helper sends invalid pixels at full reactivity. For motion and depth alone, import only that pair and call `kvStoreMotion(p,z,motion,valid)`. The helpers already flip the output pixel and the Y component of the vector when exporting.

## Name the replacement point

```json
{
  "images": [
    {
      "binding": 11,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 12,
      "previous": 13,
      "samplePrevious": true,
      "publish": "resolve",
      "valid": "historyReady"
    },
    {
      "binding": 14,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    }
  ],
  "presentation": {
    "color": 14,
    "resolve": {
      "pass": "resolve",
      "target": 11
    }
  }
}
```

Write a real `resolve` pass for the native path. The external service can replace it, so keep any unrelated outputs in a separate pass. In a subsequent display pass include [api/resolved.glsl](../../../../src/main/resources/voxel/api/resolved.glsl) after the camera block and read `kvResolved(uv)`. Use `displaySize` for the final pass. Avoid applying an extra vertical flip or a second TAA.

[Download Layer Study](../../downloads/layers.zip) to see a full export, a simple native [history](../buffers/history.md) and a display pass.
