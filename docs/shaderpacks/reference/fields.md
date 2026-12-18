# JSON field index

Look up a path under the file that owns it. `[]` marks one element of an array. `*` stands for a name you choose. The last column shows a sample value or links to a multiline example. Each example shows where the field belongs. Merge it into your existing file and keep its other required fields. The [binding guide](../architecture/bindings.md) walks through a complete declaration and its shader.

## pack.json

[Usage and examples](pack/pack-json.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `pack.api` | `integer` | `Required` | API version, exactly 8. | `8` |
| `pack.id` | `string` | `Required` | Stable pack identifier. Use lower-case ASCII letters, digits, underscores and hyphens. | `"dawn"` |
| `pack.name` | `string` | `Required` | Display name in the pack selector. | `"Dawn"` |
| `pack.resources` | `path` | `Required` | Resource declarations relative to `kavora/`. | `"graph/resources.json"` |
| `pack.graph` | `path` | `Required` | Ordered array of operations relative to `kavora/`. | `"graph/passes.json"` |
| `pack.scene` | `path` | `None` | Scene program declarations and captures. | `"graph/scene.json"` |
| `pack.options` | `path` | `None` | Menu definitions, screen layouts and presets. | `"options.json"` |
| `pack.frame` | `path` | `None` | Expressions and uniform data. | `"graph/frame.json"` |
| `pack.prelude` | `path` | `None` | Shared GLSL inserted before compute sources. Relative to `programs/`. | `"common.glsl"` |
| `pack.blockMaterials` | `path` | `None` | Block classification and custom material fields. | `"materials.json"` |
| `pack.host` | `object` | `Game default` | Effects and terrain visibility policy. | [Example](#example-packhost) |
| `pack.host.owns` | `string[]` | `[]` | Game draws or effects the pack takes responsibility for. | [Example](#example-packhostowns) |
| `pack.host.visibility` | `object` | `Game default` | Terrain culling policy. | [Example](#example-packhostvisibility) |
| `pack.host.visibility.terrain` | `enum` | `"vanilla"` | `vanilla` follows game culling. `render_distance` keeps terrain through the selected view distance. | `"render_distance"` |
| `pack.sections` | `WorldGrid` | `None` | Dense section window for cells, precipitation and lights. | [Example](#example-packsections) |
| `pack.region` | `WorldGrid` | `None` | Section window for incremental `world.region` updates. Also import `world.states`. | [Example](#example-packregion) |
| `WorldGrid.x` | `integer` | `Required` | Section count along X. Each section is 16 blocks wide. | `8` |
| `WorldGrid.y` | `integer` | `Required` | Section count along Y. Includes the vertical space above and below the camera. | `4` |
| `WorldGrid.z` | `integer` | `Required` | Section count along Z. | `8` |
| `pack.actorRadius` | `number` | `0` | Finite nonnegative capture radius in blocks. A positive value requires `scene.actors`. | `24` |
| `pack.modelTextures` | `string[]` | `[]` | Game sampler names whose handles are exposed on model draws. | [Example](#example-packmodeltextures) |
| `pack.biomes` | `BiomeRule[]` | `[]` | Rules for mapping biome identities to pack values. | [Example](#example-packbiomes) |
| `pack.biomes[].match` | `string[]` | `Required` | Biome IDs or `#` tags. An empty list needs a precipitation filter. | [Example](#example-packbiomesmatch) |
| `pack.biomes[].precipitation` | `boolean` | `Any` | Additional precipitation filter for this rule. | `false` |
| `pack.biomes[].value` | `integer` | `0` | Number returned for a matching biome. | `7` |
| `pack.jitter` | `number[][2]` | `[]` | Sequence of finite XY pairs in render pixels. Read actual offsets from the camera when reconstruction is external. | [Example](#example-packjitter) |

## Resource declarations

[Usage and examples](buffers/buffers.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `resources.imports` | `map<Import>` | `{}` | Map local aliases to game or presentation endpoints. | [Example](#example-resourcesimports) |
| `resources.imports.*.source` | `endpoint` | `Required` | Unique source path. Capture names use `attachment.name`. | `"view.color"` |
| `resources.imports.*.binding` | `integer` | `Required` | Nonnegative number in the graph binding space. | `0` |
| `resources.imports.*.vertex` | `boolean` | `false` | Also permit a compatible input buffer as a vertex stream. | `true` |
| `resources.imports.*.missing` | `enum` | `"required"` | `required` expects a capture. `zero` binds a 1 × 1 placeholder when missing. | `"zero"` |
| `resources.imports.*.valid` | `identifier` | `None` | Name for capture availability in frame expressions. Only for captures already known at evaluation. | `"hasLight"` |
| `resources.images` | `Image[]` | `[]` | Mutable pack images, each with its own extent and usage. | [Example](#example-resourcesimages) |
| `resources.images[].binding` | `integer` | `Required` | Primary binding and attachment ID. | `4` |
| `resources.images[].format` | `enum` | `Required` | Controls numeric type, bytes per pixel and storage layout qualifier. | `"rgba16f"` |
| `resources.images[].usage` | `enum[]` | `Required` | Choose storage, sampled, color or depth access. Add transferSrc or transferDst for copies. | [Example](#example-resourcesimagesusage) |
| `resources.images[].size` | `expr[2..3]` | `["w","h"]` | Two or three positive expressions, rounded up. | [Example](#example-resourcesimagessize) |
| `resources.images[].when` | `expr` | `"1"` | Early allocation predicate. Keep all active users consistent. | `"daylight"` |
| `resources.images[].sampler` | `enum` | `"linear"` | Filter and addressing mode. Use nearest for unsigned integers. | `"nearest"` |
| `resources.images[].sampled` | `integer` | `Depends on usage` | Second binding for a sampled view of a storage image. | `5` |
| `resources.images[].previous` | `integer` | `None` | Separate read-only binding for the last published result. | `6` |
| `resources.images[].publish` | `pass name` | `None` | Operation whose execution lets this image advance on submission. | `"filter"` |
| `resources.images[].samplePrevious` | `boolean` | `false` | Use a sampler for the history view of a dual-use image. | `true` |
| `resources.images[].valid` | `identifier` | `None` | Expression name indicating that a published image exists. | `"historyReady"` |
| `resources.textures` | `Texture[]` | `[]` | Static textures loaded from raw texels. | `[]` |
| `resources.textures[].binding` | `integer` | `Required` | Unique sampler binding. | `20` |
| `resources.textures[].format` | `enum` | `Required` | Texel format. Depth formats are excluded. | `"rg8"` |
| `resources.textures[].file` | `path` | `Required` | Path relative to `kavora/`. Supply raw bytes without a container header. | `"data/noise.bin"` |
| `resources.textures[].size` | `integer[2..3]` | `Required` | Two axes for a 2D image or three for a volume. | [Example](#example-resourcestexturessize) |
| `resources.textures[].layers` | `integer` | `1` | Number of array slices for a 2D texture. A volume has one layer. | `6` |
| `resources.textures[].levels` | `integer` | `1` | Mip count including the base level. Write each layer's levels consecutively. | `7` |
| `resources.textures[].sampler` | `enum` | `Required` | Explicit sampling policy for this texture. | `"periodic"` |
| `resources.textures[].requires` | `string[]` | `[]` | Device capabilities needed to use the texture. | [Example](#example-resourcestexturesrequires) |
| `resources.buffers` | `Buffer[]` | `[]` | Storage buffers with optional initial contents. | `[]` |
| `resources.buffers[].binding` | `integer` | `Required` | Unique storage buffer binding. | `21` |
| `resources.buffers[].bytes` | `expr` | `Required` | Positive multiple of four expressed as a string. With file data, use its exact decimal byte count. | `"max(1,meshQuads)*16"` |
| `resources.buffers[].file` | `path` | `None` | Initial bytes relative to the pack root. | `"data/table.bin"` |
| `resources.buffers[].vertex` | `boolean` | `false` | Permit the buffer as a vertex stream in graphics programs. | `true` |

## Presentation

[Usage and examples](output/presentation.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `resources.presentation` | `object` | `Required` | Connect final images to the display. | [Example](#example-resourcespresentation) |
| `resources.presentation.color` | `integer` | `Required` | Unconditional display-size storage image in rgba8 or r32ui. | `14` |
| `resources.presentation.foreground` | `integer` | `None` | Separate display-size image for premultiplied foreground coverage. | `15` |
| `resources.presentation.resolve` | `object` | `None` | Identify the graph operation that reconstructs HDR. | [Example](#example-resourcespresentationresolve) |
| `resources.presentation.resolve.pass` | `pass name` | `Required` | Name of the operation the loader can replace. | `"resolve"` |
| `resources.presentation.resolve.target` | `integer` | `Required` | Primary binding of the rgba16f history image written by that operation. | `11` |

## Frame data

[Usage and examples](uniforms/expressions.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `frame.queries` | `map<path>` | `{}` | Assign local identifiers to game query paths. | [Example](#example-framequeries) |
| `frame.device` | `map<path>` | `{}` | Assign identifiers to device facts. Unknown paths return zero. | [Example](#example-framedevice) |
| `frame.state` | `map<expr>` | `{}` | Initial values for persistent scalars. Access the previous value as prev.name. | [Example](#example-framestate) |
| `frame.shared` | `map<expr>` | `{}` | Early expressions shared by scene and graph logic. | [Example](#example-frameshared) |
| `frame.sceneParameters` | `expr[]` | `[]` | Ordered floats for SceneParameters, in groups of four. | [Example](#example-framesceneparameters) |
| `frame.variables` | `map<expr>` | `{}` | Expressions evaluated after capture and before graph operations. | [Example](#example-framevariables) |
| `frame.parameters` | `expr[]` | `[]` | Ordered floats for pack.parameters, in groups of four. | [Example](#example-frameparameters) |

## Graph operations

[Usage and examples](programs/program-order.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `graph[].scene` | `enum` | `Scene boundary` | Yield to a deferred game draw at this position. | `"translucent"` |
| `graph[].name` | `identifier` | `Required` | Operation identifier used for publication, diagnostics and producer references. | `"shade"` |
| `graph[].kind` | `enum` | `"program"` | Choose program, copy, acceleration or batch. | `"copy"` |
| `graph[].when` | `expr` | `"1"` | Execution predicate evaluated when recording the operation. | `"daylight&&!immersed"` |
| `graph[].requires` | `string[]` | `[]` | Full device capability paths required by this operation. | [Example](#example-graphrequires) |
| `graph[].work` | `expr[]` | `Required for program` | Compute group counts on one to three axes or vertex count and optional instance count. Each rounds up. | [Example](#example-graphwork) |
| `graph[].push` | `Constant[]` | `[]` | Ordered 32-bit scalars for the push constant block. | [Example](#example-graphpush) |
| `graph[].push[].type` | `enum` | `Required` | i32, u32 or f32. Match int, uint or float in GLSL. | `"u32"` |
| `graph[].push[].value` | `expr` | `Required` | Expression evaluated per operation. Integer results must fit exactly. | `"actorDraws"` |
| `graph[].defines` | `string[]` | `[]` | Preprocessor definitions supplied to every stage of this program. | [Example](#example-graphdefines) |
| `graph[].extensions` | `string[]` | `[]` | GLSL extensions enabled with require. Declare device requirements separately. | [Example](#example-graphextensions) |
| `graph[].once` | `boolean` | `false` | Cache after the first execution. Rebuilding the graph may run it again. | `true` |
| `graph[].changes` | `expr[]` | `None` | Run on first use or a change in any listed value. A false when invalidates the cache. | [Example](#example-graphchanges) |
| `graph[].checkpoint` | `expr` | `"0"` | A nonzero value requests a submission break. It does not declare a resource dependency. | `"fresh"` |
| `graph[].store` | `map<expr>` | `{}` | Commit named scalar updates when this operation runs. | [Example](#example-graphstore) |
| `graph[].program` | `Program` | `Required for program` | A shader program and optional graphics state. | [Example](#example-graphprogram) |
| `graph[].program.stages` | `object` | `Required` | Choose compute alone or vertex and fragment together. | [Example](#example-graphprogramstages) |
| `graph[].program.stages.compute` | `path` | `Compute only` | Filename below programs/. The loader adds the version and prelude. | `"shade.comp"` |
| `graph[].program.stages.vertex` | `path` | `Graphics only` | Graph vertex shader. Include shared declarations explicitly. | `"shadow.vert"` |
| `graph[].program.stages.fragment` | `path` | `Graphics only` | Graph fragment shader, required even for depth-only draws. | `"shadow.frag"` |
| `graph[].copy` | `object` | `Required for copy` | Copy an image into a distinct compatible image. | [Example](#example-graphcopy) |
| `graph[].copy.source` | `integer` | `Required` | Primary binding with transferSrc usage. | `4` |
| `graph[].copy.target` | `integer` | `Required` | Primary binding with transferDst usage. | `8` |

## Graphics state

[Usage and examples](programs/graphics.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `graph[].program.graphics` | `Graphics` | `Graphics only` | Raster state for a graph vertex and fragment pair. | [Example](#example-graphprogramgraphics) |
| `graphics.viewport` | `expr[4]` | `Full attachment` | Drawing extent within the attachments. | [Example](#example-graphicsviewport) |
| `graphics.topology` | `enum` | `"triangles"` | points, lines, lineStrip, triangles, triangleStrip or triangleFan. | `"triangleStrip"` |
| `graphics.cull` | `enum` | `"none"` | Which face orientation to discard. | `"back"` |
| `graphics.front` | `enum` | `"counterclockwise"` | Choose clockwise or counterclockwise winding for front faces. | `"clockwise"` |
| `graphics.colors` | `Color[]` | `[]` | Ordered color attachments matching shader output locations. | [Example](#example-graphicscolors) |
| `graphics.colors[].target` | `integer` | `Required` | Primary image binding with color usage. | `4` |
| `graphics.colors[].load` | `enum` | `"clear"` | Load the previous contents or clear before drawing. | `"load"` |
| `graphics.colors[].clear` | `number[4]` | `[0,0,0,0]` | Clear components used when the load action is clear. | [Example](#example-graphicscolorsclear) |
| `graphics.colors[].blend` | `enum` | `"replace"` | replace, alpha, premultiplied, additive or multiply. Integer attachments require replace. | `"premultiplied"` |
| `graphics.colors[].mask` | `string` | `"rgba"` | Writable channels in rgba order. Different masks or blends require independentBlend. | `"rgb"` |
| `graphics.depth` | `Depth` | `None` | Depth attachment and test policy. | [Example](#example-graphicsdepth) |
| `graphics.depth.target` | `integer` | `Required` | Primary binding with depth usage. | `7` |
| `graphics.depth.load` | `enum` | `"clear"` | Clear for the first draw or load to preserve earlier occluders. | `"load"` |
| `graphics.depth.clear` | `number` | `1` | Window depth in [0,1]. Use zero for a reversed-depth far plane. | `0` |
| `graphics.depth.compare` | `enum` | `"less"` | Comparison applied to incoming and stored values. | `"greater"` |
| `graphics.depth.write` | `boolean` | `true` | Allow passing fragments to update stored depth. | `false` |
| `graphics.streams` | `Stream[]` | `[]` | Optional vertex buffers. Pulling vertices from storage does not require a stream. | `[]` |
| `graphics.streams[].buffer` | `integer` | `Required` | Binding of a buffer that permits vertex access. | `20` |
| `graphics.streams[].stride` | `integer` | `Required` | Byte distance between consecutive records. | `24` |
| `graphics.streams[].offset` | `integer` | `0` | Bytes to skip at the beginning of the stream. | `16` |
| `graphics.streams[].rate` | `enum` | `Explicit` | Advance per vertex or per instance. | `"vertex"` |
| `graphics.streams[].attributes` | `Attribute[]` | `Required` | Inputs sourced from each record. | [Example](#example-graphicsstreamsattributes) |
| `graphics.streams[].attributes[].location` | `integer` | `0` | Location in the vertex shader. | `1` |
| `graphics.streams[].attributes[].offset` | `integer` | `0` | Byte offset within a record. Offset plus attribute width must fit the stride. | `12` |
| `graphics.streams[].attributes[].format` | `enum` | `Required` | Vertex element format. Match its numeric family and vector width in GLSL. | `"unorm8x4"` |

## Scene programs

[Usage and examples](programs/scene-programs.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `scene.programs` | `map<Program>` | `{}` | Map game stages to replacement programs. | [Example](#example-sceneprograms) |
| `scene.programs.*.vertex` | `path` | `Required` | Vertex source below programs/. Use the game stage's input vocabulary. | `"terrain.vsh"` |
| `scene.programs.*.fragment` | `path` | `Required` | Fragment source below programs/. Preserve the game's main color at location zero. | `"terrain.fsh"` |
| `scene.programs.*.attributes` | `enum[]` | `[]` | Request QuadMidUV for terrain or ObjectRef, ObjectInfo, ObjectKey and ObjectMaterial for models. | [Example](#example-sceneprogramsattributes) |
| `scene.programs.*.targets` | `string[]` | `[]` | Names of additional attachments starting at output location one. | [Example](#example-sceneprogramstargets) |
| `scene.programs.*.samplers` | `map<Sampler>` | `{}` | Map shader sampler names to pack images or textures. | [Example](#example-sceneprogramssamplers) |
| `scene.programs.*.samplers.*.binding` | `integer` | `Required` | Sampled binding number, including a secondary sampled view when necessary. | `5` |
| `scene.programs.*.samplers.*.after` | `pass name` | `Required for current images` | Producer operation for a current-frame image. It must precede the scene boundary. | `"light"` |
| `scene.programs.*.samplers.*.onSkip` | `enum` | `"required"` | required, zero or retain for a skipped current producer. Bind history explicitly for rotating images. | `"zero"` |
| `scene.attachments` | `map<Attachment>` | `{}` | Named additional render targets. | [Example](#example-sceneattachments) |
| `scene.attachments.*.format` | `enum` | `Required` | rgba8, rgba16, rgba16f, r32f, rg16f, rgba32f or r32ui. No translucent blending on integer targets. | `"rgba16f"` |
| `scene.attachments.*.lab` | `boolean` | `false` | Optional LabPBR target. Place it after ordinary attachments. Unavailable for hands. | `true` |
| `scene.surfaces` | `path` | `None` | Path to the file that classifies terrain faces. | `"surfaces.json"` |
| `scene.shadow` | `object` | `None` | Settings for the game model shadow capture. | [Example](#example-sceneshadow) |
| `scene.shadow.width` | `number` | `Required` | Width of the captured volume in blocks. | `32` |
| `scene.shadow.depth` | `number` | `Required` | Depth of the captured volume in blocks. | `128` |
| `scene.shadow.resolution` | `integer` | `Required` | Side length in texels. | `512` |
| `scene.shadow.angle` | `expr` | `Required` | Light angle expression for the projection. | `"sunAngle"` |
| `scene.shadow.when` | `expr` | `Required` | Predicate controlling the capture. | `"!nether"` |
| `surfaces.defaultValue` | `integer` | `0` | Tag for an unmatched surface. | `1` |
| `surfaces.blocks` | `Rule[]` | `[]` | Select block IDs or supported @ categories. | [Example](#example-surfacesblocks) |
| `surfaces.materials` | `Rule[]` | `[]` | Rules that select surface materials. | `[]` |
| `surfaces.sprites` | `Rule[]` | `[]` | Atlas sprite paths with the block/ prefix removed. | [Example](#example-surfacessprites) |
| `surfaces.keepBlock` | `integer[]` | `[]` | Preserve these block tags against material and sprite overrides. | [Example](#example-surfaceskeepblock) |
| `surfaces.Rule.select` | `string[]` | `Required` | Entries that match this rule. | [Example](#example-surfacesruleselect) |
| `surfaces.Rule.value` | `integer` | `0` | Compact tag in the range 0 through 31. | `4` |
| `surfaces.Rule.group` | `integer` | `0` | Face group in the range 0 through 3. | `1` |

## Settings and presets

[Usage and examples](pack/settings.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `options.options` | `Option[]` | `[]` | Ordered option definitions. | `[]` |
| `options.options[].key` | `identifier` | `Required` | Local identifier for expressions and translation keys. | `"mist"` |
| `options.options[].initial` | `integer` | `0` | Initial value in the option domain. | `65` |
| `options.options[].min` | `integer` | `Range only` | Smallest value of a range. | `0` |
| `options.options[].max` | `integer` | `Range only` | Largest value of a range. | `100` |
| `options.options[].step` | `integer` | `Required for ranges` | Increment for range controls. | `5` |
| `options.options[].choices` | `integer[]` | `None` | Explicit choice values instead of a stepped range. | [Example](#example-optionsoptionschoices) |
| `options.options[].unit` | `enum` | `"NUMBER"` | NUMBER, PCT, PX, EV or TOGGLE. EV is in tenths of a stop. TOGGLE needs 0 and 1 without choices. | `"PCT"` |
| `options.options[].labels` | `string[]` | `None` | Translation keys. Supply one per choice or max − min + 1 for a range regardless of step. | [Example](#example-optionsoptionslabels) |
| `options.options[].enabled` | `expr` | `Always` | UI condition using other option values. | `"mist>0"` |
| `options.options[].capability` | `path` | `None` | Capability required in the menu. Graph operations still need their own requires. | `"vulkan.rayQuery"` |
| `options.options[].deferred` | `boolean` | `false` | Delay changes until Apply for expensive rebuilds. | `true` |
| `options.options[].preserveHistory` | `boolean` | `false` | Permit history reuse after changing this setting. | `true` |
| `options.presets` | `Preset[]` | `[]` | Named groups of setting values. | [Example](#example-optionspresets) |
| `options.presets[].name` | `string` | `Required` | Preset display key or name. | `"quality.low"` |
| `options.presets[].values` | `map<int>` | `Required` | Assignments to declared options. | [Example](#example-optionspresetsvalues) |
| `options.pages` | `map<Page>` | `Two columns` | Named menu pages. | [Example](#example-optionspages) |
| `options.pages.*.columns` | `integer` | `Required` | Positive column count. | `2` |
| `options.pages.*.items` | `MenuItem[]` | `Required` | Controls in display order. | [Example](#example-optionspagesitems) |
| `options.pages.*.items[].option` | `identifier` | `None` | Reference to one declared setting. | `"mist"` |
| `options.pages.*.items[].page` | `identifier` | `None` | Link to a nested page. | `"lighting"` |
| `options.pages.*.items[].presets` | `boolean` | `false` | Place the preset selector here. | `true` |

## Block material rules

[Usage and examples](../how-to/materials.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `blockMaterials.defaults` | `map<float>` | `{}` | Default scalar values and names of custom attributes. | [Example](#example-blockmaterialsdefaults) |
| `blockMaterials.rules` | `Rule[]` | `[]` | Rules matching block state predicates. | [Example](#example-blockmaterialsrules) |
| `blockMaterials.rules[].blocks` | `string[]` | `Required` | Nonempty set of block IDs or # tags. The minecraft namespace is optional. | [Example](#example-blockmaterialsrulesblocks) |
| `blockMaterials.rules[].state` | `map<string>` | `Unbounded` | Additional property constraints for the block state. | [Example](#example-blockmaterialsrulesstate) |
| `blockMaterials.rules[].id` | `integer` | `0` | Material ID read with worldMaterial. | `101` |
| `blockMaterials.rules[].emissionColor` | `RGB` | `None` | Color override for emission. | `"#ff7628"` |
| `blockMaterials.rules[].emissionPower` | `number` | `No override` | Multiplier for emitted power. | `1.5` |
| `blockMaterials.rules[].attributes` | `map<float>` | `Inherit defaults` | Block-wide overrides of declared attribute names. | [Example](#example-blockmaterialsrulesattributes) |
| `blockMaterials.rules[].faces` | `map<map<float>>` | `Inherit block` | Per-face values. Face indices follow down, up, north, south, west, east. | [Example](#example-blockmaterialsrulesfaces) |

## Acceleration and batches

[Usage and examples](world/capabilities.md)

| Path | Type | Default or requirement | Meaning | Example |
| --- | --- | --- | --- | --- |
| `graph[].captureWhen` | `expr` | `"1"` | Early acceleration capture predicate. Runs before camera and game queries. | `"canTrace&&daylight"` |
| `graph[].triangles` | `TrianglePlan` | `Choose one` | Build from captured terrain triangles. | [Example](#example-graphtriangles) |
| `graph[].triangles.ranges` | `Range[]` | `Required` | Policy for each terrain layer or tag subset. | [Example](#example-graphtrianglesranges) |
| `graph[].triangles.ranges[].layer` | `enum` | `Required` | Terrain layer to match. | `"cutout"` |
| `graph[].triangles.ranges[].tags` | `integer[]` | `Whole layer` | Subset of compact tags in [0,31]. | [Example](#example-graphtrianglesrangestags) |
| `graph[].triangles.ranges[].mode` | `enum` | `Required` | omit excludes geometry. opaque commits it. candidate lets the pack test the hit. | `"candidate"` |
| `graph[].triangles.payload` | `enum` | `Required` | Choose none, candidates or all for hit data retention. | `"candidates"` |
| `graph[].triangles.attributes` | `enum[]` | `Required` | Unique selection from position, color, uv and light. Use an empty array for no payload. | [Example](#example-graphtrianglesattributes) |
| `graph[].primitives` | `PrimitivePlan` | `Choose one` | Build from a graph buffer instead of terrain ranges. | [Example](#example-graphprimitives) |
| `graph[].primitives.binding` | `integer` | `Required` | Storage binding of tightly packed primitives. | `20` |
| `graph[].primitives.type` | `enum` | `Required` | triangles stores three XYZ positions. aabbs stores minimum and maximum XYZ. | `"triangles"` |
| `graph[].primitives.count` | `expr` | `Required` | Primitive count after capture. The byte range must fit the buffer. | `"actorTriangles"` |
| `graph[].primitives.opaque` | `boolean` | `false` | Mark the supplied primitives as opaque. | `true` |
| `graph[].workspace` | `identifier` | `Required for batch` | Select the batch space shared by producers and consumers. | `"view"` |
| `resources.batch` | `Batch` | `None` | Optional matrix batch configuration. | [Example](#example-resourcesbatch) |
| `resources.batch.program` | `path` | `Required` | Batch program description. | `"graph/inference.json"` |
| `resources.batch.input` | `integer` | `Required` | Binding for input records. | `100` |
| `resources.batch.arena` | `integer` | `Required` | Workspace buffer with static data at the start. | `101` |
| `resources.batch.when` | `expr` | `Required` | Condition for activating batch work. | `"daylight"` |
| `resources.batch.spaces` | `map<Space>` | `Required` | Named workspaces. | [Example](#example-resourcesbatchspaces) |
| `resources.batch.spaces.*.size` | `expr[2]` | `Required` | Workspace extent expression. | [Example](#example-resourcesbatchspacessize) |
| `resources.batch.spaces.*.mode` | `integer` | `0` | Mode constant for plan expressions. | `1` |
| `resources.batch.spaces.*.clear` | `expr` | `Required` | When to clear the space. Populate all external input before reading it. | `"1"` |
| `batchProgram.data` | `path` | `Required` | File containing the static data prefix. | `"data/weights.bin"` |
| `batchProgram.variables` | `map<expr>` | `Required` | Named plan expressions. | [Example](#example-batchprogramvariables) |
| `batchProgram.arenaBytes` | `expr` | `Required` | Workspace capacity in bytes. | `"4096+samples*16"` |
| `batchProgram.inputBytes` | `expr` | `Required` | Input capacity in bytes. | `"samples*16"` |
| `batchProgram.kernels` | `Kernel[]` | `Required` | Compute kernel declarations. | [Example](#example-batchprogramkernels) |
| `batchProgram.kernels[].shader` | `path` | `Required` | Kernel shader source. | `"kernel.comp"` |
| `batchProgram.kernels[].channels` | `integer` | `0` | Channel count used by this kernel. | `16` |
| `batchProgram.commands` | `Command[]` | `Required` | Commands in execution order. | `[]` |
| `batchProgram.commands[].kernel` | `integer` | `0` | Zero-based index into kernels. | `0` |
| `batchProgram.commands[].groups` | `expr[3]` | `Required` | Three positive workgroup counts evaluated while planning. | [Example](#example-batchprogramcommandsgroups) |
| `batchProgram.commands[].args` | `expr[16]` | `Required` | Exactly 16 signed integers, forming a 64-byte push block. | [Example](#example-batchprogramcommandsargs) |

## Object and array examples

Each fragment shows the member inside its immediate parent. Follow the path in the heading to find that parent. For example, `resources.images[].usage` belongs inside one object in the `images` array. Open [Storage and sampled images](buffers/images.md) for a complete image declaration.

### Example `pack.host`

```json
{
  "host": {
    "owns": [
      "sky.clouds"
    ]
  }
}
```

### Example `pack.host.owns`

```json
{
  "owns": [
    "layer.hand",
    "overlay.water"
  ]
}
```

### Example `pack.host.visibility`

```json
{
  "visibility": {
    "terrain": "render_distance"
  }
}
```

### Example `pack.sections`

```json
{
  "sections": {
    "x": 8,
    "y": 4,
    "z": 8
  }
}
```

### Example `pack.region`

```json
{
  "region": {
    "x": 16,
    "y": 8,
    "z": 16
  }
}
```

### Example `pack.modelTextures`

```json
{
  "modelTextures": [
    "Sampler0"
  ]
}
```

### Example `pack.biomes`

```json
{
  "biomes": [
    {
      "match": [
        "swamp"
      ],
      "value": 2
    }
  ]
}
```

### Example `pack.biomes[].match`

```json
{
  "match": [
    "#minecraft:is_nether"
  ]
}
```

### Example `pack.jitter`

```json
{
  "jitter": [
    [
      0.25,
      -0.25
    ],
    [
      -0.25,
      0.25
    ]
  ]
}
```

### Example `resources.imports`

```json
{
  "imports": {
    "base": {
      "binding": 0,
      "source": "view.color"
    }
  }
}
```

### Example `resources.images`

```json
{
  "images": [
    {
      "binding": 3,
      "format": "rgba8",
      "usage": [
        "storage"
      ]
    }
  ]
}
```

### Example `resources.images[].usage`

```json
{
  "usage": [
    "storage",
    "sampled"
  ]
}
```

### Example `resources.images[].size`

```json
{
  "size": [
    "w/2",
    "h/2"
  ]
}
```

### Example `resources.textures[].size`

```json
{
  "size": [
    64,
    64
  ]
}
```

### Example `resources.textures[].requires`

```json
{
  "requires": [
    "vulkan.rayQuery"
  ]
}
```

### Example `resources.presentation`

```json
{
  "presentation": {
    "color": 14
  }
}
```

### Example `resources.presentation.resolve`

```json
{
  "resolve": {
    "pass": "resolve",
    "target": 11
  }
}
```

### Example `frame.queries`

```json
{
  "queries": {
    "medium": "camera.medium"
  }
}
```

### Example `frame.device`

```json
{
  "device": {
    "canTrace": "vulkan.rayQuery"
  }
}
```

### Example `frame.state`

```json
{
  "state": {
    "wet": "rain"
  }
}
```

### Example `frame.shared`

```json
{
  "shared": {
    "wet": "max(rain,prev.wet-gameDelta/40)"
  }
}
```

### Example `frame.sceneParameters`

```json
{
  "sceneParameters": [
    "wallSeconds",
    "rain",
    "daylight",
    "medium"
  ]
}
```

### Example `frame.variables`

```json
{
  "variables": {
    "needHistory": "hasPrevious&&!fresh"
  }
}
```

### Example `frame.parameters`

```json
{
  "parameters": [
    "fresh",
    "exports",
    "lab",
    "mobile"
  ]
}
```

### Example `graph[].requires`

```json
{
  "requires": [
    "vulkan.rayQuery"
  ]
}
```

### Example `graph[].work`

```json
{
  "work": [
    "w/8",
    "h/8"
  ]
}
```

### Example `graph[].push`

```json
{
  "push": [
    {
      "type": "i32",
      "value": "lab"
    }
  ]
}
```

### Example `graph[].defines`

```json
{
  "defines": [
    "QUALITY 2"
  ]
}
```

### Example `graph[].extensions`

```json
{
  "extensions": [
    "GL_EXT_ray_query"
  ]
}
```

### Example `graph[].changes`

```json
{
  "changes": [
    "voxelEpoch",
    "w"
  ]
}
```

### Example `graph[].store`

```json
{
  "store": {
    "lastBuilt": "voxelEpoch"
  }
}
```

### Example `graph[].program`

```json
{
  "program": {
    "stages": {
      "compute": "shade.comp"
    }
  }
}
```

### Example `graph[].program.stages`

```json
{
  "stages": {
    "compute": "shade.comp"
  }
}
```

### Example `graph[].copy`

```json
{
  "copy": {
    "source": 4,
    "target": 8
  }
}
```

### Example `graph[].program.graphics`

```json
{
  "graphics": {
    "colors": [
      {
        "target": 4
      }
    ]
  }
}
```

### Example `graphics.viewport`

```json
{
  "viewport": [
    "0",
    "0",
    "w",
    "h"
  ]
}
```

### Example `graphics.colors`

```json
{
  "colors": [
    {
      "target": 4
    }
  ]
}
```

### Example `graphics.colors[].clear`

```json
{
  "clear": [
    1,
    1,
    1,
    1
  ]
}
```

### Example `graphics.depth`

```json
{
  "depth": {
    "target": 7,
    "clear": 0,
    "compare": "greater"
  }
}
```

### Example `graphics.streams[].attributes`

```json
{
  "attributes": [
    {
      "location": 0,
      "format": "float3"
    }
  ]
}
```

### Example `scene.programs`

```json
{
  "programs": {
    "opaque": {
      "vertex": "t.vsh",
      "fragment": "t.fsh"
    }
  }
}
```

### Example `scene.programs.*.attributes`

```json
{
  "attributes": [
    "QuadMidUV"
  ]
}
```

### Example `scene.programs.*.targets`

```json
{
  "targets": [
    "normal",
    "mapped"
  ]
}
```

### Example `scene.programs.*.samplers`

```json
{
  "samplers": {
    "litBase": {
      "binding": 5,
      "after": "light"
    }
  }
}
```

### Example `scene.attachments`

```json
{
  "attachments": {
    "skyLight": {
      "format": "r32f"
    }
  }
}
```

### Example `scene.shadow`

```json
{
  "shadow": {
    "width": 32,
    "depth": 128,
    "resolution": 512,
    "when": "daylight",
    "angle": "sunAngle"
  }
}
```

### Example `surfaces.blocks`

```json
{
  "blocks": [
    {
      "select": [
        "@plant"
      ],
      "value": 2
    }
  ]
}
```

### Example `surfaces.sprites`

```json
{
  "sprites": [
    {
      "select": [
        "*_top"
      ],
      "value": 3
    }
  ]
}
```

### Example `surfaces.keepBlock`

```json
{
  "keepBlock": [
    1,
    2
  ]
}
```

### Example `surfaces.Rule.select`

```json
{
  "select": [
    "glass",
    "glass_pane"
  ]
}
```

### Example `options.options[].choices`

```json
{
  "choices": [
    256,
    512,
    1024
  ]
}
```

### Example `options.options[].labels`

```json
{
  "labels": [
    "quality.low",
    "quality.high"
  ]
}
```

### Example `options.presets`

```json
{
  "presets": [
    {
      "name": "quality.low",
      "values": {
        "mist": 0
      }
    }
  ]
}
```

### Example `options.presets[].values`

```json
{
  "values": {
    "mist": 0
  }
}
```

### Example `options.pages`

```json
{
  "pages": {
    "root": {
      "columns": 1,
      "items": [
        {
          "option": "mist"
        }
      ]
    }
  }
}
```

### Example `options.pages.*.items`

```json
{
  "items": [
    {
      "option": "mist"
    },
    {}
  ]
}
```

### Example `blockMaterials.defaults`

```json
{
  "defaults": {
    "rough": 0.8
  }
}
```

### Example `blockMaterials.rules`

```json
{
  "rules": [
    {
      "blocks": [
        "torch"
      ],
      "id": 1
    }
  ]
}
```

### Example `blockMaterials.rules[].blocks`

```json
{
  "blocks": [
    "#minecraft:leaves"
  ]
}
```

### Example `blockMaterials.rules[].state`

```json
{
  "state": {
    "lit": "true"
  }
}
```

### Example `blockMaterials.rules[].attributes`

```json
{
  "attributes": {
    "rough": 0.2
  }
}
```

### Example `blockMaterials.rules[].faces`

```json
{
  "faces": {
    "up": {
      "rough": 0.6
    }
  }
}
```

### Example `graph[].triangles`

```json
{
  "triangles": {
    "ranges": [
      {
        "layer": "solid",
        "mode": "opaque"
      }
    ],
    "payload": "none",
    "attributes": []
  }
}
```

### Example `graph[].triangles.ranges`

```json
{
  "ranges": [
    {
      "layer": "cutout",
      "mode": "candidate"
    }
  ]
}
```

### Example `graph[].triangles.ranges[].tags`

```json
{
  "tags": [
    4,
    5
  ]
}
```

### Example `graph[].triangles.attributes`

```json
{
  "attributes": [
    "uv"
  ]
}
```

### Example `graph[].primitives`

```json
{
  "primitives": {
    "binding": 20,
    "type": "aabbs",
    "count": "count",
    "opaque": false
  }
}
```

### Example `resources.batch`

```json
{
  "batch": {
    "program": "batch.json",
    "input": 100,
    "arena": 101,
    "when": "daylight",
    "spaces": {}
  }
}
```

### Example `resources.batch.spaces`

```json
{
  "spaces": {
    "view": {
      "size": [
        "w",
        "h"
      ],
      "mode": 0,
      "clear": "1"
    }
  }
}
```

### Example `resources.batch.spaces.*.size`

```json
{
  "size": [
    "w",
    "h"
  ]
}
```

### Example `batchProgram.variables`

```json
{
  "variables": {
    "samples": "w*h"
  }
}
```

### Example `batchProgram.kernels`

```json
{
  "kernels": [
    {
      "shader": "kernel.comp",
      "channels": 0
    }
  ]
}
```

### Example `batchProgram.commands[].groups`

```json
{
  "groups": [
    "w/8",
    "h/8",
    "1"
  ]
}
```

### Example `batchProgram.commands[].args`

```json
{
  "args": [
    "w",
    "h",
    "mode",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0",
    "0"
  ]
}
```
