# Inputs and frame variables

An input needs a binding. A query needs a local name in the frame file. Built-in frame variables are already in scope in expressions at their stated time. Send a value through [parameters](uniforms/uniforms.md) before referring to it in GLSL.

## Graph imports

[Usage and examples](buffers/buffers.md)

| Source | GLSL type | Available | Meaning | Access |
| --- | --- | --- | --- | --- |
| `view.color` | `sampler2D` | `Current operation` | Main RGBA8 view at this operation. Linear filtering, clamp to edge. Already lit with default game programs. | `textureLod(base,uv,0.)` |
| `view.depth` | `sampler2D` | `Current operation` | Main reversed window depth. Nearest filtering. Sky clears to zero. | `texelFetch(depth,p,0).r` |
| `opaque.color` | `sampler2D` | `After opaque` | Frozen color before translucent terrain. Requires a scene. | `textureLod(bg,uv,0.)` |
| `opaque.depth` | `sampler2D` | `After opaque` | Reversed depth paired with opaque.color. | `texelFetch(bgZ,p,0).r` |
| `forward.color` | `sampler2D` | `After capture` | Separate forward layer, nearest. Requires ownership of layer.forward. | `texelFetch(front,p,0)` |
| `forward.depth` | `sampler2D` | `After capture` | Depth for the forward layer. Test coverage before compositing. | `texelFetch(frontZ,p,0).r` |
| `hand.color` | `sampler2D` | `After hand` | Display-size premultiplied first-person layer, including unclassified draws. | `texelFetch(hand,p,0)` |
| `hand.depth` | `sampler2D` | `After hand` | Independent reversed hand depth. Do not unproject with the world camera. | `texelFetch(handZ,p,0).r` |
| `shadow.view` | `uniform` | `After scene` | Model shadow camera and validity. Does not cover terrain. | `api/shadow.glsl` |
| `shadow.depth` | `sampler2D` | `After shadow` | Game model shadow depth. Check the shadow camera validity first. | `texelFetch(shadowZ,p,0).r` |
| `game.blocks` | `sampler2D` | `Graph` | Game block atlas. Retain sprite bounds when offsetting UV. | `textureLod(atlas,uv,lod)` |
| `game.labIndex` | `sampler2D` | `After capture` | Material lookup data captured for the LabPBR variant. | `api/lab_sample.glsl` |
| `attachment.<name>` | `sampler2D / usampler2D` | `After draw` | Sample the named scene attachment. Match the numeric family. | `KV_BIND_SKY_LIGHT` |
| `texture:<namespace>:<path>` | `sampler2D` | `Graph` | Game texture by full resource identifier with extension. | `texture:minecraft:textures/misc/underwater.png` |
| `frame.camera` | `uniform` | `Graph` | Camera and motion block. Include camera.glsl inside an anonymous uniform block. | `api/camera.glsl` |
| `frame.environment` | `uniform` | `Graph` | Environmental values including solar angle and End flash. | `api/environment.glsl` |
| `pack.sceneParameters` | `uniform` | `Graph` | Early block of floats also available to scene programs by name. | `KV_INPUT_PACK_SCENE_PARAMETERS` |
| `pack.parameters` | `uniform` | `Graph` | Late frame parameters in declared order. Supply complete groups of four floats. | `KV_INPUT_PACK_PARAMETERS` |
| `world.cells` | `buffer` | `Graph` | Section window of two-word cells, revisions, changes and biome data. Requires sections. | `api/world.glsl` |
| `world.states` | `buffer` | `Graph` | Indexed state table and pack material values. Validate residency before lookup. | `api/world.glsl` |
| `world.geometry` | `buffer` | `Graph` | Canonical model quads, outlines and collision ranges. Also import world.states. | `api/world.glsl` |
| `world.region` | `buffer` | `Graph` | Section replacements for a persistent pack volume. Requires region and world.states. | `api/world.glsl` |
| `world.precipitation` | `buffer` | `Graph` | Height and precipitation type by near-window XZ. Requires sections. | `api/world.glsl` |
| `terrain.mesh` | `buffer` | `Graph` | Resident terrain geometry. Iterate terrainSlots and reject empty slots. | `api/terrain.glsl` |
| `terrain.changes` | `buffer` | `Graph` | Incremental section replacements and removals. Use meshChanges and reset on a new generation. | `api/terrain.glsl` |
| `terrain.octree` | `buffer` | `Graph` | Distant multiscale window in absolute coordinates. Check page tags and coverage. | `api/distant.glsl` |
| `terrain.instances` | `buffer` | `Graph` | Distant surface instance stream. Draw using surfaceInstances and reject padding. | `programs/surface.vert` |
| `scene.actors` | `buffer` | `Graph` | Current camera-relative model draws, vertices and texture handles. | `api/actors.glsl` |
| `scene.hands` | `buffer` | `Graph` | Separate first-person model stream with its own projection. | `api/actors.glsl` |
| `scene.lights` | `buffer` | `Graph` | Moving emitters and cell ranges. Requires sections. | `api/lights.glsl` |
| `scene.precipitation` | `buffer` | `Graph` | Current game precipitation columns. | `api/weather.glsl` |
| `ray.scene` | `accelerationStructureEXT` | `After build` | Acceleration structure after the build. Guard the consumer with rays. | `api/geometry.glsl` |
| `ray.sections` | `buffer` | `After build` | Per-instance data for terrain ray candidates and hits. | `api/geometry.glsl` |
| `present.hdr` | `storage rgba16f` | `exports` | Writable HDR color for external reconstruction. | `kvStoreFrame` |
| `present.depth` | `storage r32f` | `exports` | Writable frame depth for temporal processing. | `kvStoreMotion` |
| `present.motion` | `storage rg16f` | `exports` | Writable screen displacement for temporal processing. | `kvStoreMotion` |
| `present.reactive` | `storage r8` | `exports` | Writable reactive mask for external reconstruction. | `kvStoreFrame` |

## Game queries

[Usage and examples](uniforms/queries.md)

Choose a short local name in `frame.json`. Put the alias on the left and the path from the table on the right. You can then use `medium` in expressions.

```json
{
  "queries": {
    "medium": "camera.medium"
  }
}
```

| Path | Type | Meaning | Example alias |
| --- | --- | --- | --- |
| `weather.radius` | `int` | Radius of this frame's precipitation columns in blocks. | `radius` |
| `options.particles` | `int` | 0 minimal, 1 decreased, 2 all. | `particles` |
| `camera.biome` | `int` | Pack biome value at the eye. | `eyeZone` |
| `player.biome` | `int` | Pack biome value at the player's feet. Zero without a player. | `zone` |
| `player.mainHand.blockLight` | `int` | Emission of the main-hand block, 0 to 15. | `mainLamp` |
| `player.offHand.blockLight` | `int` | Emission of the off-hand block, 0 to 15. | `offLamp` |
| `camera.medium` | `enum` | 0 none, 1 water, 2 lava, 3 powder snow, 4 atmospheric fog. | `medium` |
| `camera.fogColor.r` | `float` | Red component of the camera fog color. | `fogR` |
| `camera.fogColor.g` | `float` | Green component of the camera fog color. | `fogG` |
| `camera.fogColor.b` | `float` | Blue component of the camera fog color. | `fogB` |
| `camera.skyColor.r` | `float` | Red component of the camera sky probe. | `skyR` |
| `camera.skyColor.g` | `float` | Green component of the camera sky probe. | `skyG` |
| `camera.skyColor.b` | `float` | Blue component of the camera sky probe. | `skyB` |
| `camera.firstPerson` | `bool` | One in first person, zero in third person. | `first` |
| `camera.skyLight` | `int` | Sky light level in the eye cell, 0 to 15. | `sky` |
| `camera.blockLight` | `int` | Block light level in the eye cell, 0 to 15. | `light` |
| `biome.precipitation` | `enum` | Local precipitation at the camera. 0 none, 1 rain, 2 snow. | `precip` |
| `player.brightness` | `float` | Brightness from the lightmap state. | `brightness` |
| `player.nightVision` | `float` | Current night vision strength. | `nightBoost` |
| `player.darkness` | `float` | Darkness effect scale. Avoid applying the game's effect twice. | `dark` |
| `player.blindness` | `float` | Blindness strength for visibility attenuation. | `blind` |
| `player.hurt` | `number` | Remaining hurt time in ticks. | `hurt` |
| `player.nausea` | `float` | Current nausea strength. | `nausea` |
| `world.ticks` | `integer` | World tick counter. Reduce to a periodic phase before sending a float. | `ticks` |
| `world.time` | `integer` | Time of day on the game clock. | `clock` |
| `world.moonPhase` | `integer` | Moon phase index from the camera probe. | `phase` |
| `world.moonAngle` | `float` | Moon angle in radians. | `lunar` |
| `world.thunder` | `float` | Interpolated storm intensity, 0 to 1. | `storm` |
| `world.lightningFlash` | `bool` | True while the lightning flash timer is active. | `flash` |

## Device properties

[Usage and examples](world/capabilities.md)

Choose a short local name in `frame.json`. Put the alias on the left and the path from the table on the right. You can then use `canTrace` in expressions.

```json
{
  "device": {
    "canTrace": "vulkan.rayQuery"
  }
}
```

| Path | Type | Meaning | Example alias |
| --- | --- | --- | --- |
| `vulkan.rayQuery` | `bool` | The device exposes the ray query path. | `canTrace` |
| `compute.matrixBatch` | `bool` | Matrix batches are supported. | `canBatch` |
| `present.inputs` | `bool` | The presentation path accepts temporal inputs. | `canExport` |
| `vulkan.independentBlend` | `bool` | Different blend states or color masks per target. | `canMix` |
| `vulkan.indexedTextures` | `bool` | Model texture indexing support. | `canIndex` |
| `limits.samplers` | `integer` | Sampler limit. | `maxMaps` |
| `limits.storageRange` | `integer` | Maximum storage buffer range in bytes. | `maxSSBO` |
| `limits.storageAlignment` | `integer` | Storage offset alignment in bytes. | `align` |
| `limits.pushDescriptors` | `integer` | Maximum push descriptors. | `descriptors` |
| `limits.allocation` | `integer` | Maximum single allocation in bytes. | `maxAlloc` |

## Before scene capture

[Usage and examples](uniforms/expressions.md)

| Name | Unit | Meaning | Example |
| --- | --- | --- | --- |
| `daylight` | `bool` | Overworld sky type. True even at midnight. | `daylight&&sunY>0` |
| `end` | `bool` | End sky type. | `end?1:0` |
| `nether` | `bool` | Nether dimension. | `!nether` |
| `worldPages` | `pages` | Product of the sections dimensions, zero if absent. | `worldPages*4096` |
| `regionPages` | `pages` | Product of the region dimensions, zero if absent. | `regionPages*16` |
| `w` | `px` | Render width. | `w/8` |
| `h` | `px` | Render height. | `h/8` |
| `outW` | `px` | Display width. | `outW/8` |
| `outH` | `px` | Display height. | `outH/8` |
| `debugView` | `int` | Active diagnostic selection. | `debugView==2` |
| `sunAngle` | `rad` | Solar angle in radians. An Overworld sun direction is (−sin(a), cos(a), 0). | `cos(sunAngle)` |
| `rain` | `0..1` | Instantaneous precipitation intensity. | `1-rain` |
| `eyeX` | `blocks` | World X coordinate of the eye. | `floor(eyeX/16)` |
| `eyeY` | `blocks` | World Y coordinate of the eye. | `eyeY-64` |
| `eyeZ` | `blocks` | World Z coordinate of the eye. | `floor(eyeZ/16)` |
| `gameDelta` | `s` | Nonnegative game time step, zero on the first frame. | `pow(.5,gameDelta/40)` |
| `wallDelta` | `s` | Elapsed wall time since the previous frame, initially zero. | `min(wallDelta,.1)` |
| `wallSeconds` | `s` | Accumulated wall time. | `wallSeconds%3600` |
| `travel` | `blocks` | Distance between the two camera positions. | `hasPrevious&&travel<1` |
| `advance` | `s` | Change in the game clock. | `abs(advance)` |
| `sunTravel` | `rad` | Absolute angular change of the sun. | `sunTravel>.001` |
| `solarTurn` | `rad` | Signed wrapped previous minus current solar angle. | `sin(solarTurn)` |
| `rainChange` | `0..1` | Absolute change in precipitation intensity. | `rainChange>.1` |
| `seconds` | `s` | Game render time. | `seconds%65536` |
| `lastTime` | `s` | Previous game render time. | `seconds-lastTime` |
| `immersed` | `bool` | True when the camera is in water. | `!immersed` |
| `temporal` | `bool` | Temporal processing is in use, by the pack or loader. | `temporal&&hasPrevious` |
| `reconstruct` | `bool` | An external reconstruction provider is active. | `!reconstruct` |
| `trace` | `bool` | Acceleration capture has been selected and permitted. Check rays after the build. | `trace&&daylight` |
| `horizon` | `bool` | Distant rendering is active. Individual pages may be unavailable. | `horizon&&daylight` |
| `hasPrevious` | `bool` | Previous camera state is available. | `hasPrevious&&!mediumChanged` |
| `mediumChanged` | `bool` | Camera medium changed since the previous frame. | `!mediumChanged` |

## After capture and during execution

[Usage and examples](uniforms/expressions.md)

| Name | Unit | Meaning | Example |
| --- | --- | --- | --- |
| `weatherColumns` | `columns` | Number of game precipitation columns. | `weatherColumns/64` |
| `captured` | `bool` | Terrain capture actually ran. | `captured&&daylight` |
| `surface` | `bool` | There are drawable distant surface instances. | `surface&&horizon` |
| `lab` | `bool` | Lab index capture is available. Check individual map flags separately. | `lab&&captured` |
| `mobile` | `bool` | Moving light data is available. Check before querying movingRange. | `mobile` |
| `exports` | `bool` | The current frame requests presentation inputs. | `exports` |
| `fresh` | `bool` | Graph or state was rebuilt. Initialize persistent data. | `fresh&&!published` |
| `distantDirty` | `bool` | Distant data has outstanding updates. | `distantDirty&&horizon` |
| `regionChanges` | `entries` | Section replacements including removals this frame. | `regionChanges` |
| `regionMoved` | `bool` | Region origin changed. | `regionMoved` |
| `voxelEpoch` | `index` | Near-world revision for invalidating work. | `voxelEpoch!=lastBuilt` |
| `worldGeneration` | `generation` | State table generation. Reset cached state handles when it changes. | `worldGeneration` |
| `actorDraws` | `batches` | Number of captured actor draws. | `actorDraws/64` |
| `actorVertices` | `vertices` | Vertices in the current actor stream. | `max(1,actorVertices)*16` |
| `actorTriangles` | `triangles` | Supported actor triangles for instanced drawing. | `actorTriangles` |
| `handDraws` | `batches` | Number of captured hand draws. | `handDraws/64` |
| `handVertices` | `vertices` | Vertices in the hand stream. | `handVertices/64` |
| `handTriangles` | `triangles` | Triangles in the hand stream. | `handTriangles` |
| `stateCount` | `states` | Number of addressable block states. | `stateCount/64` |
| `geometryWords` | `uint` | Block geometry length in 32-bit words. | `geometryWords*4` |
| `changedSections` | `sections` | Near sections requiring updates. | `changedSections` |
| `meshGeneration` | `generation` | Terrain mesh generation. Rebuild on change. | `meshGeneration` |
| `meshChanges` | `sections` | Number of section updates in the terrain stream. | `meshChanges` |
| `meshQuads` | `quads` | Quad count in the update stream only. | `meshQuads/64` |
| `surfaceInstances` | `instances` | Distant surface instance count, including padding. | `surfaceInstances` |
| `terrainSlots` | `slots` | Upper bound for the resident quad scan. Test each slot with terrainQuad. | `terrainSlots` |
| `terrainEpoch` | `index` | Revision advanced by distant updates. | `terrainEpoch` |
| `matrix` | `bool` | The current matrix batch is available. | `matrix&&daylight` |
| `rays` | `bool` | Only after the acceleration operation. True for a usable build. Cannot size a buffer or supply a frame parameter. | `!rays` |
