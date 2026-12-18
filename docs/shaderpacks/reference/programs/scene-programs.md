# Scene programs

**Selected by**  `scene.programs` in the file named by `pack.scene`.\
**Stages**  A vertex and fragment pair for each draw you replace.\
**Binding model**  Named game inputs, optional vertex attributes, `SceneParameters` and declared scene samplers.

## Which program runs?

| Program | Geometry | Primary output | Additional targets |
| --- | --- | --- | --- |
| `opaque` | Solid and cutout terrain | Color at 0 | Locations 1 onward |
| `translucent` | Blended terrain including water | Color at 0 | Locations 1 onward, with blending |
| `actor` | Supported entity, block entity and model draws | Color at 0 in the color variant | Locations 0 onward in `ACTOR_DATA` |
| `hand` | Supported first-person hand draws | Color at 0 in the color variant | Locations 0 onward in `HAND_DATA` |
| `shadow` | Local actor sun projection | Depth | None |

Kavora retains the game's geometry submission and vertex formats. A mod with its own private rendering path may never enter one of these programs. Keep a meaningful result for unknown actors. Don't infer a material from a missing attribute.

## Declare the draw

```json
{
  "surfaces": "surfaces.json",
  "attachments": {
    "skyLight": {
      "format": "r32f"
    }
  },
  "programs": {
    "opaque": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "targets": [
        "skyLight"
      ]
    },
    "translucent": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "samplers": {
        "litBase": {
          "binding": 5,
          "after": "light"
        }
      }
    }
  }
}
```

The pair may use the same files for both draws. The loader builds separate variants. Under `CUTOUT` apply the original alpha threshold before writing any attachments. Under `TRANSPARENT` the sampler `litBase` is available in this example. Only the opaque branch writes `layout(location=1) out float skyLight;`. See [the complete terrain fragment shader](../../../../examples/shaderpacks/layers/kavora/programs/terrain.fsh).

## Surface classification

The file named by `surfaces` can contain a compact tag table.

```json
{
  "defaultValue": 0,
  "blocks": [
    {
      "select": [
        "water"
      ],
      "value": 1
    },
    {
      "select": [
        "@leaves"
      ],
      "value": 2
    }
  ]
}
```

In a terrain vertex program after `_vert_init()`, evaluate `uint tag = (_material_params >> 3u) & 31u;`. Forward it as a `flat` unsigned integer. The low three bits belong to Sodium. Tags range from 0 to 31. Match the specific block, material or sprite with the most useful distinction for this draw. Use [block state attributes](../world/cells.md) when the classification must be available off screen.

## Actor and hand variants

Keep vertex displacement, cutout and depth identical in the ordinary color and data variants. The data pass can only identify fragments that line up with the original depth. A depth mismatch often shows up as scattered holes along silhouettes. `ACTOR_BLEND` and `HAND_BLEND` describe blended draws. `BLOCK_INPUT` changes the base attributes. The [attribute overview](../attributes/attributes.md) lists both layouts.

## Local actor shadow

To request the actor-only depth path, supply both `programs.shadow` and `scene.shadow`. The latter specifies `resolution`, positive `width` and `depth`, an `angle` expression and `when`. Import `shadow.view` and `shadow.depth` into a graph program. This projection contains supported actors. For a full terrain map, schedule a [separate graphics draw](graphics.md).
