# Textures and storage buffers

**Location**  `resources.textures[]`, `resources.buffers[]` or `resources.imports`.\
**Paths**  Pack files are relative to `kavora/`. A game texture uses its resource identifier.

## Load a noise tile

```json
{
  "textures": [
    {
      "binding": 20,
      "file": "data/noise.bin",
      "format": "rg8",
      "size": [
        64,
        64
      ],
      "layers": 1,
      "levels": 1,
      "sampler": "periodic"
    }
  ]
}
```

```glsl
layout(binding=20) uniform sampler2D noiseTile;
vec2 noiseAt(ivec2 p) {
    return textureLod(noiseTile, (vec2(p) + 0.5) / 64.0, 0.0).rg;
}
```

The file contains 4096 interleaved red and green byte pairs, exactly 8192 bytes. A PNG has a header and compressed data. Decode it before packaging. A static texture cannot have a depth format.

For a 2D array, write each layer in order. Within a layer, write mip 0 first, then successive smaller levels. Each dimension at mip `m` is `max(1, base >> m)`. The last possible level has all axes equal to 1. A volume texture uses a third size component and cannot also have array layers. Use `sampler2DArray` for layers and `sampler3D` for a volume.

## Read a resource-pack texture

```json
{
  "imports": {
    "underwater": {
      "binding": 8,
      "source": "texture:minecraft:textures/misc/underwater.png"
    }
  }
}
```

```glsl
layout(binding=KV_BIND_UNDERWATER) uniform sampler2D overlay;
```

This asks Minecraft for the named texture, including resource-pack replacements. Use the full file path with extension. A sprite in the block atlas has its own UV rectangle. It is not addressed by passing its sprite name to this import.

## Allocate records

```json
{
  "buffers": [
    {
      "binding": 21,
      "bytes": "max(1,actorVertices)*16",
      "vertex": true
    },
    {
      "binding": 22,
      "bytes": "256",
      "file": "data/palette.bin"
    }
  ]
}
```

```glsl
layout(std430,binding=21) buffer Points { vec4 position[]; };
layout(std430,binding=22) readonly buffer Palette { vec4 colors[16]; };
```

The first buffer can hold one `vec4` per actor vertex and can serve as a vertex stream. Use the real vertex count for work, even though the buffer has a one-record minimum. Initialize every record before reading it, including after resizing. A `vec3[]` in `std430` also has a 16-byte stride.

`bytes` is a string expression yielding a positive multiple of four. With `file` it must be a decimal constant equal to the file length. The second buffer has 16 entries of four 32-bit floats each.
