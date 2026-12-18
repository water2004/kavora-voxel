# Graphics programs

**Valid in**  A graph program with both `vertex` and `fragment` stages and a `graphics` object.\
**Work**  Vertex count, followed by an optional instance count.\
**Targets**  Pack-owned two-dimensional images with `color` or `depth` usage.

## Draw a depth map

This example uses a square image declared in `resources.images`. It stores the depth of the surface closest to the sun. Its numerical convention is chosen by the pack.

```json
{
  "binding": 13,
  "format": "depth32f",
  "usage": [
    "depth",
    "sampled"
  ],
  "size": [
    "1024",
    "1024"
  ],
  "sampler": "nearest"
}
```

Place this pass before the program that will read the depth.

```json
{
  "name": "land",
  "program": {
    "stages": {
      "vertex": "sun.vert",
      "fragment": "sun.frag"
    },
    "graphics": {
      "topology": "triangleStrip",
      "depth": {
        "target": 13,
        "load": "clear",
        "clear": 0,
        "compare": "greater",
        "write": true
      }
    }
  },
  "push": [
    {
      "type": "f32",
      "value": "-sin(sunAngle)"
    },
    {
      "type": "f32",
      "value": "cos(sunAngle)"
    }
  ],
  "work": [
    "4",
    "terrainSlots"
  ]
}
```

The [vertex program](../../../../examples/course/kavora/programs/sun.vert) uses `gl_InstanceIndex` to select a quad and `gl_VertexIndex` to select one corner. It requires `terrain.mesh` and `frame.camera`. The [fragment program](../../../../examples/course/kavora/programs/sun.frag) reads `game.blocks` and discards transparent texels. Use the companion [sun projection](../../../../examples/course/kavora/programs/sun.glsl) in the reader too. Clearing to zero and keeping larger depths leaves the nearest blocker. To add actors in a second draw, use `"load":"load"` to preserve the terrain.

## Read the result

In a later graph program declare `layout(binding=13) uniform sampler2D shadowMap;`. In this example the image has no storage usage, so the primary binding is also the sampler. A receiver is shadowed when the stored blocker depth is greater than the receiver depth plus the chosen bias.

```glsl
float z = textureLod(shadowMap, shadowUV, 0.0).r;
bool blocked = z > receiverDepth + bias;
```

Never read an active attachment in its own draw, even using another alias. Use a prior snapshot or a different destination. A draw with zero instances can still clear an attachment. Guard the operation itself if the old contents must survive.

## Color and depth state

`graphics.colors` lists color targets in fragment output order. Each entry has its own `target`, `load`, `clear`, `blend` and `mask`. All targets must have the same extent. The default viewport covers the entire target. A custom `viewport` is `[x,y,width,height]` expressed in pixels.

- `load` accepts `clear`, `load` and `discard`. A discarded region must be overwritten before it is read.
- `blend` accepts `replace`, `alpha`, `premultiplied`, `additive` and `multiply`. Integer targets require `replace`. Different blend states or write masks across attachments require independent blending.
- Depth defaults to clear 1, comparison `less` and writes enabled. For a reversed projection choose both clear and comparison explicitly. Set `write:false` to test without changing the stored depth.
- Topologies are `points`, `lines`, `lineStrip`, `triangles`, `triangleStrip` and `triangleFan`. The default is triangles, with no culling and counterclockwise front faces.

## Vertex streams

For fixed attributes, enable `vertex:true` on the source buffer and provide a stream. Offsets and stride are **bytes**. The following stream supplies `layout(location=0) in vec3 position;`.

```json
{
  "streams": [
    {
      "buffer": 20,
      "stride": 12,
      "offset": 0,
      "rate": "vertex",
      "attributes": [
        {
          "location": 0,
          "offset": 0,
          "format": "float3"
        }
      ]
    }
  ]
}
```

A shader can alternatively fetch from an SSBO with the vertex and instance indices. That is how the example above avoids depending on the game's internal vertex layout. [Geometry streams](../world/meshes.md) lists the public accessors.
