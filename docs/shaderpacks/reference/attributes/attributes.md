# Vertex attributes

Scene vertex shaders run on Minecraft or Sodium geometry. The original draw supplies the base vertex format. A pack can ask for five additional attributes by name in `scene.json`. Graph draws instead use [vertex streams or shader-side vertex fetch](../programs/graphics.md).

## Terrain

The `opaque` and `translucent` programs receive Sodium's compact terrain format. Use the game-supplied decoder before reading the fields. A minimal working vertex program is [terrain.vsh](../../../../examples/shaderpacks/layers/kavora/programs/terrain.vsh).

| Value after `_vert_init()` | What it represents |
| --- | --- |
| `_vert_position` | Position inside a section, in blocks. Add the section and region offset before projection. |
| `_vert_color` | Vertex color, including the tint carried by the mesh. Multiply the atlas sample by it. |
| `_vert_tex_diffuse_coord` | Base atlas coordinates. Apply the same inset as the terrain program when sampling the atlas. |
| `_vert_tex_diffuse_coord_bias` | Direction for the texture inset used with `u_TexCoordShrink`. |
| `_vert_tex_light_coord` | Packed light-map coordinates converted by the Sodium header. The Layer Study example maps the two channels to 0–1. |
| `_material_params` | Low three bits contain Sodium material information. The upper five expose the pack's surface tag. |
| [QuadMidUV](quad-mid-uv.md) | Optional center of the quad's original UVs. |

Kavora doesn't expose an Iris `at_tangent` input. For normal mapping, retain the position and UV gradients of the actual face. The [LabPBR path](../../guides/rendering/advanced.md) uses derivatives in the fragment shader. `QuadMidUV` alone contains no information about a face's orientation.

## Actors and hands

The common base fields are `Position`, `Color` and `UV0`. The normal entity layout adds `UV1`, `UV2` and `Normal`. In the `BLOCK_INPUT` variant the input at location 3 is `UV2`. Keep references to unavailable fields inside the matching preprocessor branch. Inspect [the actor vertex example](../../../../packs/kavora-voxel/programs/scene/actor.vsh) for the actual branches. The optional motion stream `ObjectDelta` is valid under `MOTION_READ`.

| Optional input | Type | Use it when you need… |
| --- | --- | --- |
| [ObjectRef](object-ref.md) | `uint` | A link from a visible fragment to the current draw and its vertices. |
| [ObjectInfo](object-info.md) | `uvec4` | The owner category, type, item and display context. |
| [ObjectKey](object-key.md) | `uvec4` | A per-object key for identification across draws. |
| [ObjectMaterial](object-material.md) | `uvec4` | The source texture, pipeline, flags or alpha cutoff. |

Only `ObjectRef` requires the corresponding geometry stream. None of these four inputs is available on the `shadow` program. Names are case-sensitive. Request each attribute once per program. Use `flat` for integer varyings between vertex and fragment stages. A varying location in these examples is available only if your existing program hasn't used it already.
