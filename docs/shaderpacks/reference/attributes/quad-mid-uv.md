# QuadMidUV

```glsl
in vec2 QuadMidUV;
```

**Valid programs**  `opaque` and `translucent` scene vertex shaders.\
**Format**  `RG16_UNORM`. Both components are normalized atlas coordinates.\
**Frequency**  One value per quad, repeated at each of its four vertices.

`QuadMidUV` is the arithmetic mean of the original four UV pairs **before** Sodium applies its edge inset. It identifies the center of the area that this face actually uses. A half-height side face may use only the upper half of a sprite. Its midpoint then lies above the sprite center. Two quads on the same block can have different centers.

## Request the attribute

Add `attributes` to the terrain program in the file selected by `pack.scene`. The following fragment enables it for opaque and cutout terrain. Add it separately to `translucent` if you need it there.

```json
{
  "programs": {
    "opaque": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "attributes": [
        "QuadMidUV"
      ]
    }
  }
}
```

## Use it in a vertex shader

The following changes fit [Layer Study's terrain vertex program](../../../../examples/shaderpacks/layers/kavora/programs/terrain.vsh). Add the declaration above and a new varying. Insert the assignment inside `main` after `_vert_init()`.

```glsl
layout(location=4) out vec2 fromCenter;
// Inside main, after _vert_init()
fromCenter = _vert_tex_diffuse_coord - QuadMidUV;
```

In `terrain.fsh` declare `layout(location=4) in vec2 fromCenter;`. After the alpha test, use this as a temporary output instead of the normal color.

```glsl
color = vec4(fromCenter.x > 0.0 ? 1.0 : 0.0,
             fromCenter.y > 0.0 ? 1.0 : 0.0, 0.0, 1.0);
```

The four quadrants meet near the face's UV center. With a high-resolution texture pack the same test still works, since neither input is expressed in texels. For a texel offset, multiply the difference by `vec2(textureSize(u_BlockTex, 0))` in the fragment program.

## Direction and precision

The sign of `fromCenter.y` tells you which side of the **texture** a vertex occupies. Rotated or mirrored UVs can put that side at the bottom of the model. To anchor grass, check the model's UV orientation and limit the effect to the appropriate surface tag. Quantization can move a midpoint slightly. Avoid testing for exact equality with a computed float.

See [surface tags](../programs/scene-programs.md) for selecting faces and [the attribute overview](attributes.md) for the other terrain inputs.
