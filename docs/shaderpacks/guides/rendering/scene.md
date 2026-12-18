# Choose a game draw stage

Start by identifying the draw that actually contains the missing information. If you need the original model UV, work before rasterization discards it. If you need a neighboring pixel, work after the image exists.

| Stage | Information available | A useful test |
| --- | --- | --- |
| `opaque` | Sodium solid and cutout terrain | Output a solid color only where the alpha test passes |
| `translucent` | Blended terrain and explicitly bound sampled images | Tint water using a saved lit background |
| `actor` | Supported entity, item and block entity draws | Highlight an [object type](../../reference/attributes/object-info.md) |
| `hand` | First-person geometry under its own projection | Compare coverage with [hand.color](../../reference/buffers/attachments.md) |
| `shadow` | Supported game model depth | Visualize the projection before using it |

## Preserve the primary draw

The game still owns the draw call and supplies its attributes and named uniforms. Keep the transform, alpha test and texture sampling of a working stage while adding a single extra output. In a replay such as `ACTOR_DATA`, the first data output starts at location 0. Use the same position and discard decision as in the color program or the depth test will reject different fragments.

Review [fixed and optional attributes](../../reference/attributes/attributes.md) and [scene program variants](../../reference/programs/scene-programs.md) before adding varyings.

## Read a pack value

A scalar animation clock goes in `SceneParameters`. A static or published-history sampler can be bound without waiting on a producer. A current image requires an earlier producer and the appropriate deferred boundary. See [the working water example](../../how-to/riverbed.md). On a skipped producer, `required` demands a valid result, `zero` supplies a zero image and `retain` keeps eligible storage. Bind the previous view explicitly for rotating images.

## Choose a shadow path

Declaring `scene.shadow` and its program gives an actor projection. Its width and depth are in blocks, resolution in texels. Check `shadowView.valid` before sampling. For shadows that include a mountain, draw the [terrain mesh](../../reference/world/meshes.md) from the same light projection as the actors.
