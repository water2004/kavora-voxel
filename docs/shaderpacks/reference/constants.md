# Formats, samplers and flags

Within a family the constant name describes how the value is interpreted. A state bit, a draw flag and a terrain layer can have the same numeric value. Test each against its own field.

## Image formats

[Usage and examples](buffers/images.md)

| Format | Bytes per pixel | Type | Usage |
| --- | --- | --- | --- |
| `r8` | `1` | `UNORM` | Single normalized mask or coverage value. |
| `rg8` | `2` | `UNORM` | Pair of normalized scalars. |
| `rgba8` | `4` | `UNORM` | Normalized color, often the final display target. |
| `rg16` | `4` | `UNORM` | Two normalized 16-bit components. |
| `rgba16` | `8` | `UNORM` | Four normalized 16-bit components. |
| `r16f` | `2` | `float` | Single half float for scalar lighting. |
| `rg16f` | `4` | `float` | Half-float pair for motion or moments. |
| `rgba16f` | `8` | `float` | Four half floats for linear HDR and a fourth payload channel. |
| `r32f` | `4` | `float` | Full-precision scalar for depth-like data or measurements. |
| `rgba32f` | `16` | `float` | Four full-precision channels. |
| `r32ui` | `4` | `uint` | One unsigned integer for IDs or packed words. |
| `rg32ui` | `8` | `uint` | Two unsigned 32-bit words. |
| `rgba16ui` | `8` | `uint` | Four unsigned 16-bit channels. |
| `rgba32ui` | `16` | `uint` | Four unsigned 32-bit words. |
| `depth16` | `2` | `depth` | 16-bit depth target. Cannot be a storage image. |
| `depth32f` | `4` | `depth` | Floating-point depth attachment. Cannot be a storage image. |

## Samplers

[Usage and examples](buffers/assets.md)

| Name | Filter | Addressing and levels |
| --- | --- | --- |
| `nearest` | `nearest` | Base level, clamp to edge. Use for depth and integer classifications. |
| `linear` | `linear` | Base level, clamp to edge. Default for dynamic color images. |
| `mipmapped` | `linear` | Use supplied mip levels and clamp to edge. |
| `periodic` | `linear` | Repeat UV for tiled data with mip levels. |
| `longitude` | `linear` | Repeat U, clamp V for a longitude map. |

## Effect ownership

[Usage and examples](pack/effects.md)

| Name | Requires | Responsibility |
| --- | --- | --- |
| `layer.hand` | `scene + hand` | Draw or composite the first-person layer. Read hand.color after the boundary. |
| `layer.forward` | `scene` | Separate forward colors and depth for the pack to composite. |
| `sky.clouds` | `None` | Suppress game clouds. Supply cloud visibility and depth handling. |
| `weather.precipitation` | `None` | Handle precipitation. Column data is available through scene.precipitation. |
| `particles.rain_splash` | `None` | Take over splash particles. |
| `particles.underwater` | `None` | Take over underwater particles. |
| `overlay.water` | `None` | Take over the water overlay. |
| `overlay.vignette` | `None` | Take over the game vignette. Apply it once in the final color treatment. |

## Scene constants

[Usage and examples](world/world-data.md)

| Name | Value | Meaning |
| --- | --- | --- |
| `STATE_AIR` | `1u` | A resident air state. |
| `STATE_SOLID_RENDER` | `2u` | Solid-render state flag. Test actual geometry separately. |
| `STATE_DYNAMIC_SHAPE` | `4u` | World-dependent shape. A missing canonical box is inconclusive. |
| `STATE_INVISIBLE` | `8u` | Invisible game render type. |
| `STATE_WATER` | `16u` | Contains water. |
| `STATE_LAVA` | `32u` | Contains lava. |
| `STATE_SOURCE` | `64u` | Fluid source state. |
| `STATE_FLUID_BLOCK` | `128u` | Fluid block. |
| `STATE_BLOCK_ENTITY` | `256u` | Has a block entity. |
| `OWNER_NONE` | `0u` | No owner metadata. |
| `OWNER_ENTITY` | `1u` | Owner is an entity. |
| `OWNER_BLOCK_ENTITY` | `2u` | Owner is a block entity. |
| `FEATURE_BATCH` | `0u` | Raw draw batch. |
| `FEATURE_MODEL` | `1u` | Submitted model. |
| `FEATURE_BLOCK` | `2u` | Submitted block. |
| `FEATURE_ITEM` | `3u` | Submitted item. |
| `FEATURE_CUSTOM` | `4u` | Custom submission. |
| `FEATURE_MOVING_BLOCK` | `5u` | Moving block. |
| `DRAW_BLEND` | `1u` | Blended draw. |
| `DRAW_CULL` | `2u` | Face culling enabled. |
| `DRAW_OUTLINE` | `4u` | Outline draw. |
| `DRAW_CUTOUT` | `8u` | Alpha-tested surface. |
| `DRAW_SECONDARY` | `16u` | Secondary draw such as a repeated detail layer. |
| `ATTR_COLOR` | `1u` | Vertex color available. |
| `ATTR_UV` | `2u` | UV available. |
| `ATTR_OVERLAY` | `4u` | Overlay coordinates available. |
| `ATTR_LIGHT` | `8u` | Lightmap coordinates available. |
| `ATTR_NORMAL` | `16u` | Normal available. |
| `TRIANGLES` | `1u` | Independent triangles. |
| `QUADS` | `2u` | Four-corner faces. |
| `TRIANGLE_STRIP` | `3u` | Triangle strip with alternating winding. |
| `TRIANGLE_FAN` | `4u` | Triangle fan around one corner. |
| `TERRAIN_SOLID` | `0u` | Solid resident terrain layer. |
| `TERRAIN_CUTOUT` | `1u` | Alpha-tested resident terrain layer. |
| `TERRAIN_TRANSLUCENT` | `2u` | Translucent resident terrain layer. |
| `TERRAIN_WATER` | `3` | Distant water. |
| `TERRAIN_LEAVES` | `4` | Distant foliage. |
| `TERRAIN_GLASS` | `5` | Distant glass. |
| `TERRAIN_PARTIAL` | `6` | Distant partial block. |
| `TERRAIN_EMISSIVE` | `7` | Distant luminous surface. |
