# Structure members and macros

The byte offsets below are for the named uniform blocks. For packed data use the public accessors listed under [GLSL functions](symbols.md). Keep every field in a camera block, including unused members.

## Camera

[Usage and examples](uniforms/camera.md)

| Member | Type | Byte offset | Meaning |
| --- | --- | --- | --- |
| `Camera.inverseVP` | `mat4` | `0` | Inverse jittered transform from clip coordinates to an eye-relative point. Preserve reversed window Z. |
| `Camera.vp` | `mat4` | `64` | Current eye-relative world axes to homogeneous clip coordinates. |
| `Camera.previousVP` | `mat4` | `128` | Previous eye-relative transform. On reset the current transform is reused. |
| `Camera.cameraProjection` | `mat4` | `192` | Game projection including bob and jitter. |
| `Camera.viewRotation` | `mat4` | `256` | Current view rotation. |
| `Camera.unjitteredProjection` | `mat4` | `320` | Projection without temporal jitter. |
| `Camera.previousProjection` | `mat4` | `384` | Previous unjittered projection, current on reset. |
| `Camera.previousViewRotation` | `mat4` | `448` | Previous view rotation. |
| `Camera.previousViewOrigin` | `ivec3` | `512` | Previous integer anchor in blocks. |
| `Camera.externalReconstruction` | `int` | `524` | One during loader reconstruction. |
| `Camera.viewOrigin` | `ivec3` | `528` | Integer world anchor for local positions. |
| `Camera.frameNumber` | `int` | `540` | Current frame index. |
| `Camera.viewEye` | `vec3` | `544` | Eye offset in blocks from the current integer anchor. |
| `Camera.previousFrameAvailable` | `int` | `556` | One if the previous camera is usable. Check individual history flags too. |
| `Camera.viewDelta` | `vec3` | `560` | Current eye minus previous eye in blocks. |
| `Camera.terrainDistance` | `float` | `572` | Terrain visibility distance in blocks. |
| `Camera.jitterPixels` | `vec4` | `576` | Current XY and previous ZW offsets in bottom-left render pixels. |
| `Camera.viewSize` | `ivec2` | `592` | Render width and height in pixels. |
| `Camera.displaySize` | `ivec2` | `600` | Display width and height in pixels. |
| `Camera.kvEyeOffset` | `vec3` | `608` | Optical translation folded into the current projection. |
| `Camera.previousOpticalOffset` | `vec3` | `624` | Previous optical translation used in motion calculations. |

## Environment and model shadow

[Usage and examples](uniforms/uniforms.md)

| Member | Type | Byte offset | Meaning |
| --- | --- | --- | --- |
| `Environment.solarAngle` | `float` | `0` | Solar angle in radians. Check dimension before interpreting it. |
| `Environment.precipitationStrength` | `float` | `4` | Instantaneous precipitation strength. |
| `Environment.wallDelta` | `float` | `8` | Elapsed real time in seconds since the previous frame. |
| `Environment.worldWasEdited` | `int` | `12` | One for a world edit. Use the changed section set for local invalidation. |
| `Environment.endFlash` | `vec4` | `16` | End flash direction in XYZ and strength in W. Independent of lightning. |
| `Environment.worldPosition` | `vec3` | `32` | Eye coordinates. X and Z are signed remainders modulo 65536. Y is unchanged. |
| `Environment.gameSeconds` | `float` | `44` | Rendering clock in game seconds. |
| `shadowView.projection` | `mat4` | `0` | Eye-relative positions to homogeneous model shadow coordinates with reversed depth. |
| `shadowView.width` | `float` | `64` | Projection width in blocks. |
| `shadowView.depth` | `float` | `68` | Projection depth in blocks. |
| `shadowView.texelSize` | `float` | `72` | World width per shadow texel. |
| `shadowView.valid` | `int` | `76` | Zero when no projection is available. Skip the depth read in this case. |

## Block states and world storage

[Usage and examples](world/cells.md)

| Member | Type | Meaning |
| --- | --- | --- |
| `BlockStateData.identity` | `uvec4` | State handle, block handle, flags and emitted light level. |
| `BlockStateData.color` | `uvec4` | Map color, dye or 0xffffffff, mean particle color and sprite group. |
| `BlockStateData.rule` | `uvec4` | Material ID, emission override or sentinel, power bits and attribute row. |
| `BlockStateData.shapes` | `uvec4` | Outline offset and count in XY, collision offset and count in ZW. |
| `BlockStateData.mesh` | `uvec4` | Baked quad offset and count, followed by fluid information. |
| `BlockStateData.offset` | `vec4` | Model offset sampled at the origin. Position-dependent offsets may differ. |
| `BlockStateData.sprite` | `vec4` | UV rectangle of the particle or still-fluid sprite. |
| `BlockStateData.lab` | `vec4` | Linear mean RGB weighted by the material mask. Sample the texture for a particular pixel. |
| `BlockBounds.lo` | `vec3` | Lower corner in local block coordinates. |
| `BlockBounds.hi` | `vec3` | Upper corner in local block coordinates. |
| `RegionChange.slot` | `uint` | Destination slot in the persistent region. |
| `RegionChange.offset` | `int` | Zero removes, negative aliases near data, positive addresses this update stream. Never retain the offset. |
| `worldCells` | `uvec2[]` | Two-word cells in wrapped section storage. |
| `sectionRevision` | `uint[]` | Per-section revisions for cache validation. |
| `changedSectionCount` | `uint` | Length of the changed slot list. |
| `changedSectionSlots` | `uint[]` | Replacement slots for the current frame. |
| `editedPages` | `uint[]` | Edit bitset with 32 pages per word. Distinct from section replacements. |
| `noiseBiomes` | `uint[]` | Biome samples on the game's coarse grid. |
| `worldStates` | `BlockStateData[]` | State table indexed by a resident cell's state. |
| `modelAttributes` | `float[]` | Pack attribute rows, including per-face overrides. |
| `geometryWords` | `uint[]` | Canonical geometry words. Read with stateBounds and quad accessors. |
| `regionWords` | `uint[]` | Transient replacement records. Use regionChange and regionState. |
| `precipitation` | `uint[]` | Precipitation data indexed in the near window. |

## Actors, hands and weather

[Usage and examples](world/meshes.md)

| Member | Type | Meaning |
| --- | --- | --- |
| `actorCounts` | `uvec4` | Draw count, vertex count, triangle count and word offset of the draw table. |
| `handCounts` | `uvec4` | Hand draw count, vertex count, triangle count and draw table offset. |
| `handVP` | `mat4` | Projection applied to a hand vertex position without world jitter. |
| `ActorDraw.firstVertex` | `uint` | Absolute first vertex index in the current stream. |
| `ActorDraw.vertices` | `uint` | Vertex count of the draw. |
| `ActorDraw.firstTriangle` | `uint` | First triangle in the global stream. Subtract it to obtain a draw-local triangle index. |
| `ActorDraw.topology` | `uint` | Triangles, quads, strip or fan. Use the topology helpers. |
| `ActorDraw.owner` | `uint` | Owner category. Zero indicates unknown ownership. |
| `ActorDraw.type` | `uint` | Object type ID for comparison with KV_ID. |
| `ActorDraw.item` | `uint` | Item ID or zero when absent. |
| `ActorDraw.display` | `uint` | Item display context ID. |
| `ActorDraw.key` | `uvec4` | UUID words from low to high or packed block position in XY. Unknown keys cannot identify a previous draw. |
| `ActorDraw.textureId` | `uint` | Base texture identifier. Use the texture accessor to sample a handle. |
| `ActorDraw.pipeline` | `uint` | Source render pipeline identifier. |
| `ActorDraw.flags` | `uint` | Draw flags and packed feature and attribute fields. Use the accessors. |
| `ActorDraw.cutoff` | `float` | Alpha threshold. A negative value means no numeric cutoff is known. |
| `ActorVertex.position` | `vec3` | Deformed position in eye-relative world axes. Hands include view-model motion. |
| `ActorVertex.color` | `vec4` | Vertex tint and opacity. Check ATTR_COLOR. |
| `ActorVertex.uv` | `vec2` | Original texture coordinates. Check ATTR_UV. |
| `ActorVertex.overlay` | `uvec2` | Packed overlay coordinate pair. Check ATTR_OVERLAY. |
| `ActorVertex.light` | `uvec2` | Lightmap coordinates. Check ATTR_LIGHT. |
| `ActorVertex.normal` | `vec3` | Decoded normal if ATTR_NORMAL exists. Otherwise derive a face normal from the triangle. |
| `WeatherColumn.xz` | `ivec2` | Absolute block XZ of the column. |
| `WeatherColumn.bottom` | `int` | Absolute bottom Y. |
| `WeatherColumn.top` | `int` | Absolute top Y. |
| `WeatherColumn.uv` | `vec2` | Offset in texture repeats. |
| `WeatherColumn.light` | `uint` | Packed block and sky light. |
| `WeatherColumn.pad` | `uint` | Padding. Ignore. |
| `rainCount` | `uint` | Number of rain columns at the beginning of the array. |
| `snowCount` | `uint` | Snow column count immediately after the rain columns. |
| `weatherRadius` | `int` | Radius of the current precipitation grid in blocks. |
| `weatherIntensity` | `float` | Current precipitation strength. |
| `columns` | `WeatherColumn[]` | Read rainCount + snowCount entries. |

## Terrain and ray hits

[Usage and examples](world/meshes.md)

| Member | Type | Meaning |
| --- | --- | --- |
| `TerrainVertex.position` | `vec3` | Section-local position. Subtract the integer view origin before converting the section offset to float. |
| `TerrainVertex.uv` | `vec2` | Atlas UV pair. |
| `TerrainVertex.color` | `vec4` | Decoded vertex color. |
| `TerrainVertex.light` | `uvec2` | Two unnormalized light bytes. |
| `TerrainVertex.tag` | `uint` | Compact surface tag from 0 through 31. |
| `TerrainVertex.material` | `uint` | Low three bits of the original material flags. |
| `meshHeader` | `uvec4` | Changed sections, changed quads, generation and a reserved field. |
| `MeshChange.section` | `ivec3` | Absolute section being replaced. |
| `MeshChange.first` | `uint` | Index of the first quad in this update stream. |
| `MeshChange.layers` | `uvec3` | Quad counts for solid, cutout and translucent layers. |
| `MeshChange.present` | `bool` | False removes the section. True with no quads represents known empty space. |
| `Octant.level` | `int` | Log2 traversal cell width. Advance by one shifted left by level. |
| `Octant.lod` | `int` | Material detail level independent of traversal width. |
| `Octant.kind` | `int` | Zero for no hit. Interpret water, leaves, glass, partial and emissive with TERRAIN constants. |
| `Octant.paint` | `uint` | Upper 16 bits hold a state handle. Lower 16 bits hold RGB565 biome tint. |
| `Octant.low` | `float` | Lower occupied bound in absolute world Y. |
| `Octant.high` | `float` | Upper occupied bound in absolute world Y. |
| `rays.anchor` | `ivec4` | Acceleration anchor XYZ and table mask W. |
| `rays.extent` | `vec4` | World extent of the acceleration window. |
| `rays.slots` | `RaySlot[]` | Section table indexed by the instance custom index. |
| `RaySlot.section` | `ivec4` | Absolute section XYZ. A zero W means invalid. |
| `RaySlot.faces` | `RayFaces` | Payload reference. Never dereference an absent payload. |
| `RaySlot.counts` | `uvec2` | Opaque and candidate quad counts. |
| `RayFace.data` | `RayFaces` | Compressed face records for this instance. |
| `RayFace.offset` | `uint` | Quad word offset calculated by rayFace. |
| `RayFace.first` | `uint` | First corner of this triangle, 0 or 2. |
| `LabSample.normal` | `vec3` | Mapped normal, or the input geometric normal without a normal map. |
| `LabSample.ao` | `float` | Material occlusion, default 1. |
| `LabSample.spec` | `vec4` | Raw normalized specular channels. Check flags first. |
| `LabSample.flags` | `uint` | Bit 0 indicates a valid normal map. Bit 1 indicates a valid specular map. |

## Generated defines and scene variants

[Usage and examples](pack/preprocessor.md)

| Macro | Available for | Meaning |
| --- | --- | --- |
| `KV_API` | `graph` | Pack API version. |
| `KV_BIND_*` | `import` | Binding number derived from a local import alias. |
| `KV_INPUT_*` | `fixed input` | Binding number for a standard source path. |
| `KV_SECTIONS` | `sections` | Integer XYZ section counts. |
| `KV_PAGE_COUNT` | `sections` | Number of near pages. |
| `KV_REGION` | `region` | Integer XYZ incremental region dimensions. |
| `KV_REGION_PAGES` | `region` | Number of region pages. |
| `KV_MODEL_CHANNELS` | `graph` | Number of requested model texture channels. |
| `KV_TEXTURE_*` | `modelTextures` | Channel index derived from a requested sampler name. |
| `KV_MODEL_INDEXING` | `indexed textures` | Model texture indexing is available. |
| `KV_ATTR_*` | `defaults` | Column index for a declared block attribute. |
| `KV_ATTRIBUTE_COUNT` | `defaults` | Number of scalar attribute columns. |
| `KV_ATTRIBUTE_WORDS` | `defaults` | Word count used for attribute storage. |
| `KV_MATERIAL_STRIDE` | `defaults` | Material row stride including face overrides. |
| `KV_TERRAIN_VERTEX_WORDS` | `terrain stream` | Words per packed terrain vertex. |
| `KV_TERRAIN_QUAD_WORDS` | `terrain stream` | Words per terrain quad. |
| `KV_TERRAIN_CHANGE_WORDS` | `terrain stream` | Words per change record. |
| `KV_TERRAIN_PAGE_QUADS` | `terrain stream` | Quad capacity of one mesh page. |
| `KV_TERRAIN_PAGE_HEADER_WORDS` | `terrain stream` | Words in a resident mesh page header. |
| `KV_TERRAIN_PAGE_WORDS` | `terrain stream` | Complete mesh page stride in words. |
| `KV_RAY_STRIDE` | `triangle payload` | Hit record stride in words. |
| `KV_RAY_ALL` | `triangle payload` | One for all faces, zero for candidates only. |
| `KV_RAY_POSITION` | `request position` | Word offset of hit position payload. |
| `KV_RAY_UV` | `request uv` | Word offset of hit UV payload. |
| `KV_RAY_COLOR` | `request color` | Word offset of hit color payload. |
| `KV_RAY_LIGHT` | `request light` | Word offset of hit light payload. |
| `KV_TEMPORAL_HDR` | `resolve` | Temporal HDR output contract is active. |
| `KV_RESOLVED_BINDING` | `resolve` | Resolved sampling binding. Read through kvResolved. |
| `KV_ID` | `source` | Compile a resource identifier string to an unsigned comparison value. |
| `CUTOUT` | `opaque` | Terrain cutout variant. Perform the material alpha test. |
| `TRANSPARENT` | `translucent` | Translucent terrain variant. |
| `USE_VERTEX_COMPRESSION` | `Sodium` | Sodium compressed terrain vertex input. |
| `BLOCK_INPUT` | `models` | Block-style model vertex input. |
| `NO_OVERLAY` | `models` | Overlay attribute omitted. |
| `ALPHA_CUTOUT` | `models` | Alpha-tested model variant. |
| `ACTOR_BLEND` | `actor` | Blended actor draw. |
| `ACTOR_DATA` | `actor` | Actor data replay. Its first data target is at location zero. |
| `MOTION_READ` | `actor` | ObjectDelta stream present for this variant. |
| `HAND_BLEND` | `hand` | Blended hand draw. |
| `HAND_DATA` | `hand` | Hand data replay into separate attachments. |
| `LAB_TARGET` | `actor` | An additional actor material target is available. |
| `LAB_PBR` | `material rules` | A LabPBR path exists for this draw. |
| `LAB_SINGLE` | `model textures` | Independent companion textures bypass the atlas index. |
| `LAB_HAS_N` | `LAB_SINGLE` | Normal sampler u_LabNormal is bound. |
| `LAB_HAS_S` | `LAB_SINGLE` | Specular sampler u_LabSpecular is bound. |
| `LAB_ATLAS` | `pack` | Base atlas sampler supplied before including lab_sample.glsl. |
| `LAB_NORMAL` | `pack` | Independent normal sampler, default LAB_ATLAS. |
| `LAB_SPECULAR` | `pack` | Independent specular sampler, default LAB_ATLAS. |
| `LAB_RAY` | `pack` | Skip screen parallax for a ray hit. |
