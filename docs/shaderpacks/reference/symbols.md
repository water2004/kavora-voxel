# GLSL function index

Each row gives the exact return type, parameters, required input and a call site. Open a header to inspect the full declaration and conditions. Bind [graph resources](buffers/buffers.md) before using the accessors.

## api/actors.glsl

[Open header](../../../src/main/resources/voxel/api/actors.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `uint actorFeature(ActorDraw d)` | `actors or hands` | Decode the submission feature from the draw flags. A raw batch may lack per-object information. | `uint f=actorFeature(d);` |
| `uint actorAttributes(ActorDraw d)` | `actors or hands` | Decode the mask of available vertex attributes before reading optional fields. | `bool valid=(actorAttributes(d)&ATTR_UV)!=0u;` |
| `ivec3 actorBlockPos(ActorDraw d)` | `OWNER_BLOCK_ENTITY` | Decode the packed block position of a block entity with a valid owner key. | `ivec3 b=actorBlockPos(d);` |
| `uint triangleCount(ActorDraw d)` | `ActorDraw` | Count triangles for the draw topology. | `uint count=triangleCount(d);` |
| `uvec3 triangleVertices(ActorDraw d,uint i)` | `ActorDraw` | Convert a draw-local triangle number to three absolute stream vertex indices. | `uvec3 indices=triangleVertices(d,i);` |
| `uvec2 actorPair(uint p)` | `packed field` | Split a word into low and high unsigned 16-bit components. | `uvec2 pair=actorPair(packed);` |
| `ActorDraw actorDraw(uint index)` | `scene.actors` | Read a draw by index below actorCounts.x. | `ActorDraw d=actorDraw(index);` |
| `uint actorTexture(uint draw,uint channel)` | `scene.actors + modelTextures` | Read this frame's one-based texture handle for a draw and requested channel. | `uint h=actorTexture(i,KV_TEXTURE_Sampler0);` |
| `ActorVertex actorVertex(uint index)` | `scene.actors` | Read a deformed vertex below actorCounts.y. | `ActorVertex v=actorVertex(ids.x);` |
| `ActorDraw handDraw(uint index)` | `scene.hands` | Read a first-person draw below handCounts.x. | `ActorDraw d=handDraw(index);` |
| `uint handTexture(uint draw,uint channel)` | `scene.hands + modelTextures` | Read a hand texture handle for this frame. | `uint h=handTexture(i,KV_TEXTURE_Sampler0);` |
| `ActorVertex handVertex(uint index)` | `scene.hands` | Read a first-person vertex below handCounts.y. | `vec4 clip=handVP*vec4(handVertex(i).position,1.);` |

## api/distant.glsl

[Open header](../../../src/main/resources/voxel/api/distant.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `float terrainExit(vec3 relative,vec3 dir)` | `terrain.octree` | Ray parameter at the edge of horizontal coverage from an eye-relative origin. A vertical ray inside coverage has a very large exit. | `float t=terrainExit(origin,dir);` |
| `bool terrainAvailable()` | `terrain.octree` | Check distant generation and height range. Validate each page separately. | `if (!terrainAvailable()) return;` |
| `ivec4 terrainBounds()` | `terrain.octree` | Absolute XZ bounds in blocks. XY inclusive minimum, ZW exclusive maximum. | `ivec4 rect=terrainBounds();` |
| `int terrainCeiling()` | `terrain.octree` | Absolute upper Y of the distant window. | `int top=terrainCeiling();` |
| `ivec2 terrainHeights(int page)` | `terrain.octree` | Absolute lower and upper height bounds for a valid page. | `ivec2 heights=terrainHeights(page);` |
| `int terrainSlot(ivec2 chunk)` | `terrain.octree` | Directory slot for an absolute chunk. The page tag is still unchecked. | `int slot=terrainSlot(chunk);` |
| `int terrainPage(ivec2 chunk)` | `terrain.octree` | Look up a tagged page for an absolute chunk. Check for a negative result. | `int page=terrainPage(block.xz>>4);` |
| `int terrainSpan(ivec2 chunk,out int base)` | `terrain.octree` | Return an aligned traversal span of 256, 64 or 16 blocks. Only skip an empty span when base is negative. | `int width=terrainSpan(chunk,base);` |
| `int columnKind(uvec3 data)` | `terrain.octree` | Decode the surface category. Zero indicates no surface. | `int kind=columnKind(data);` |
| `float columnTop(uvec3 data)` | `terrain.octree` | Read the absolute surface height. | `float top=columnTop(data);` |
| `float columnGround(uvec3 data)` | `terrain.octree` | Read the absolute bed height for a water column. | `float bed=columnGround(data);` |
| `uvec3 skyProjection(int base,ivec2 column)` | `terrain.octree` | Sample the highest visible surface and bed at absolute XZ on a valid page. | `uvec3 s=skyProjection(page,p.xz);` |
| `Octant octantAt(int base,ivec3 p,bool mesh)` | `terrain.octree` | Query the occupied interval at an absolute cell. Use this for caves and overhangs. | `Octant o=octantAt(page,p,false);` |
| `uvec3 terrainSample(int base,ivec3 cell,Octant o,out bool overhead)` | `terrain.octree` | Decode an octant into a surface record and report occlusion above it. | `uvec3 d=terrainSample(page,p,o,overhead);` |
| `uint terrainState(Octant o)` | `terrain.octree` | Extract the state handle of a valid distant sample. | `uint id=terrainState(o);` |
| `vec3 terrainColor(uint paint)` | `terrain.octree` | Unpack the low RGB565 tint bits to normalized color. | `vec3 c=terrainColor(o.paint);` |

## api/geometry.glsl

[Open header](../../../src/main/resources/voxel/api/geometry.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `bool meshPresent(ivec3 section)` | `ray.sections` | Check acceleration coverage of an absolute section. | `bool present=meshPresent(section);` |
| `RayFace rayFace(uint instance,uint geometry,uint primitive)` | `ray.sections + payload` | Look up a face using instance custom index, geometry index and primitive index. Do not read opaque faces with candidates-only payloads. | `RayFace f=rayFace(instance,g,primitive);` |
| `uint rayTag(RayFace face)` | `ray.sections + payload` | Return the compact hit tag. | `uint tag=rayTag(f);` |
| `uint rayLayer(RayFace face)` | `ray.sections + payload` | Return the original terrain layer. | `uint layer=rayLayer(f);` |
| `uint rayCorner(RayFace face,uint i)` | `ray.sections + payload` | Map triangle corner 0 through 2 to quad corner 0 through 3. | `uint corner=rayCorner(f,0u);` |
| `vec2 rayUv(RayFace face,uint i)` | `payload uv` | Read one corner's texture coordinates. | `vec2 uv=rayUv(f,0u);` |
| `vec2 rayUv(RayFace face,vec2 b)` | `payload uv` | Interpolate UV with weights (1−x−y, x, y). | `vec2 uv=rayUv(f,bary);` |
| `vec4 rayColor(RayFace face,uint i)` | `payload color` | Fetch color from the requested payload. | `vec4 c=rayColor(f,0u);` |
| `uvec2 rayLight(RayFace face,uint i)` | `payload light` | Fetch light information from the requested payload. | `uvec2 l=rayLight(f,1u);` |
| `vec3 rayPosition(RayFace face,uint i)` | `payload position` | Read a position from the requested payload. | `vec3 p=rayPosition(f,2u);` |

## api/lab_sample.glsl

[Open header](../../../src/main/resources/voxel/api/lab_sample.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `vec4 labEntry(int i)` | `u_LabIndex` | Look up the sprite's material metadata. | `vec4 header=labEntry(0);` |
| `float labLevel(sampler2D source,vec2 dx, vec2 dy, vec2 extent)` | `Lab textures` | Select the LabPBR level for the given footprint. | `float lod=labLevel(tex,du,dv,rect.zw);` |
| `vec2 labCoord(vec4 rect, vec2 st, float mip)` | `Lab textures` | Map base coordinates into the companion texture region. | `vec2 p=labCoord(rect,st,lod);` |
| `vec4 labNormal(vec4 rect, vec2 st, float level)` | `LAB_NORMAL` | Decode tangent-space normal information. | `vec4 data=labNormal(rect,st,lod);` |
| `vec2 labParallax(vec2 st, vec2 ray, vec4 rect, float level)` | `LAB_NORMAL` | Offset UV for relief mapping with a valid tangent frame. | `vec2 hit=labParallax(st,ray,rect,lod);` |
| `LabSample sampleLab(inout vec2 uv, vec2 du, vec2 dv, vec3 n, vec3 p, vec3 dx, vec3 dy)` | `Lab variant` | Read material maps. Use the updated UV for the base color and flags to test validity. | `LabSample m=sampleLab(uv,du,dv,n,p,dx,dy);` |

## api/lights.glsl

[Open header](../../../src/main/resources/voxel/api/lights.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `uvec2 movingRange(vec3 p)` | `scene.lights + sections` | Return a half-open index range for a window-local position. | `uvec2 span=movingRange(p);` |
| `vec4 movingRecord(uint i)` | `scene.lights` | Read four floats at a word offset in the emitter buffer. | `vec4 lamp=movingRecord(movingData.words[i]);` |

## api/model_textures.glsl

[Open header](../../../src/main/resources/voxel/api/model_textures.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `vec4 modelSampleLod(uint handle,vec2 uv,float lod,vec4 fallback)` | `modelTextures` | Sample the current model channel at explicit LOD. A missing handle returns the supplied fallback. | `vec4 c=modelSampleLod(h,uv,0.,vec4(1.));` |
| `ivec2 modelTextureSize(uint handle,int lod)` | `modelTextures` | Return dimensions of the selected model texture. | `ivec2 size=modelTextureSize(h,0);` |
| `vec4 modelFetch(uint handle,ivec2 pixel,int lod,vec4 fallback)` | `modelTextures` | Fetch a texel from the current model handle with an explicit fallback. | `vec4 c=modelFetch(h,p,0,vec4(1.));` |

## api/resolved.glsl

[Open header](../../../src/main/resources/voxel/api/resolved.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `vec4 kvResolved(ivec2 p)` | `frame.camera + resolve` | Read a resolved output texel in the pack's coordinate convention. | `vec3 c=kvResolved(p).rgb;` |
| `vec4 kvResolved(vec2 uv)` | `frame.camera + resolve` | Sample resolved output in normalized coordinates with the provider orientation applied. | `vec3 c=kvResolved(uv).rgb;` |

## api/temporal.glsl

[Open header](../../../src/main/resources/voxel/api/temporal.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `ivec2 kvFramePixel(ivec2 pixel)` | `present.depth + motion` | Convert a pack pixel to the external output orientation. | `ivec2 target=kvFramePixel(p);` |
| `void kvStoreMotion(ivec2 pixel, float depth, vec2 velocity, bool valid)` | `present.depth + motion` | Export reversed depth and previous-minus-current displacement in render pixels. Invalid motion is written as zero. | `kvStoreMotion(p,z,speed,valid);` |
| `void kvStoreFrame(ivec2 pixel, vec3 hdr, float depth, vec2 velocity, float reactive, bool valid)` | `four present.* inputs` | Export unexposed linear HDR, depth, motion and reactivity. An invalid history forces full reactivity. | `kvStoreFrame(p,hdr,z,speed,.1,valid);` |

## api/terrain.glsl

[Open header](../../../src/main/resources/voxel/api/terrain.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `vec3 terrainPosition(uvec2 words)` | `packed vertices` | Decode a packed position in section-local blocks. | `vec3 v=terrainPosition(words);` |
| `vec2 terrainUv(uint word)` | `packed vertices` | Decode texture coordinates from a packed terrain vertex. | `vec2 uv=terrainUv(word);` |
| `uvec2 terrainLight(uint word)` | `packed vertices` | Extract the two light bytes. | `uvec2 levels=terrainLight(word);` |
| `TerrainVertex decodeTerrainVertex(uvec2 position, uint color, uint uv, uint attr)` | `packed vertices` | Unpack one terrain vertex including material bits and tag. | `TerrainVertex t=decodeTerrainVertex(pos,c,tuv,a);` |
| `uint terrainPageOffset(uint slot)` | `terrain.mesh` | Find the packed resident page for the supplied index. | `uint base=terrainPageOffset(slot);` |
| `bool terrainQuad(uint slot,out ivec3 section,out uint layer)` | `terrain.mesh` | Validate a resident slot and return absolute section and layer. Skip padding. | `if (!terrainQuad(slot,section,layer)) return;` |
| `TerrainVertex terrainVertex(uint slot,uint vertex)` | `terrain.mesh` | Read corner 0 through 3 of a valid resident quad. | `TerrainVertex v=terrainVertex(slot,i);` |
| `MeshChange meshChange(uint i)` | `terrain.changes` | Read a section change by index below meshChanges. | `MeshChange c=meshChange(i);` |
| `uint meshLayer(MeshChange change,uint localQuad)` | `terrain.changes` | Determine the terrain layer of a quad local to a change record. | `uint layer=meshLayer(c,index);` |
| `TerrainVertex meshVertex(uint quad,uint vertex)` | `terrain.changes` | Fetch corner 0 through 3 at a global quad index in the update stream. | `TerrainVertex v=meshVertex(c.first+index,corner);` |

## api/view.glsl

[Open header](../../../src/main/resources/voxel/api/view.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `vec3 kvViewPosition(vec2 uv,float depth)` | `frame.camera` | Unproject UV and reversed window depth to world axes relative to the eye. | `vec3 p=kvViewPosition(uv,z);` |
| `vec3 kvOpticalOffset()` | `frame.camera` | Return the optical offset folded into the camera projection. | `vec3 d=normalize(p-kvOpticalOffset());` |
| `vec3 kvViewRay(vec2 uv)` | `frame.camera` | Return a world direction corrected for projection translation. | `vec3 dir=kvViewRay(uv);` |
| `mat4 kvPerspective(mat4 projection)` | `frame.camera` | Recover the pure perspective component from the supplied projection. | `mat4 P=kvPerspective(unjitteredProjection);` |
| `mat4 kvOpticalView(mat4 projection,mat4 rotation)` | `frame.camera` | Reconstruct optical view rotation from projection and view rotation. | `mat4 R=kvOpticalView(previousProjection,previousViewRotation);` |
| `vec3 kvPreviousOpticalOffset()` | `frame.camera` | Return the previous frame's optical offset. | `vec3 before=kvPreviousOpticalOffset();` |
| `vec3 kvOpticalDelta()` | `frame.camera` | Combine view displacement and current minus previous optical offsets. | `vec3 before=p+kvOpticalDelta();` |

## api/world.glsl

[Open header](../../../src/main/resources/voxel/api/world.glsl)

| Signature | Requires | Behavior | Call |
| --- | --- | --- | --- |
| `bool worldContains(ivec3 p)` | `sections` | Check whether a window-local block lies within the near extent. | `bool inside=worldContains(p);` |
| `ivec3 worldWrap(ivec3 q)` | `sections` | Wrap signed coordinates into nonnegative window coordinates. | `ivec3 s=worldWrap(absoluteBlock);` |
| `ivec3 worldSlot(ivec3 p)` | `sections + camera` | Convert a local cell to its stable wrapped slot using the integer world origin. | `ivec3 s=worldSlot(p);` |
| `int worldPageIndex(ivec3 q)` | `sections` | Flatten a wrapped page coordinate in XZY order. | `int page=worldPageIndex(slot>>4);` |
| `ivec3 worldPagePosition(int index)` | `sections` | Recover XYZ page coordinates from the linear page index. | `ivec3 section=worldPagePosition(page);` |
| `int worldPage(ivec3 p)` | `sections + camera` | Return the wrapped page for a local cell. | `int page=worldPage(p);` |
| `int worldCellIndex(ivec3 p)` | `world.cells` | Compute the address of an in-range cell in paged storage. | `int index=worldCellIndex(p);` |
| `uvec2 worldCell(ivec3 p)` | `world.cells` | Read a window-local cell. Out-of-range cells are unknown. | `uvec2 cell=worldCell(p);` |
| `uvec2 pageBiome(uint page,uint quart)` | `world.cells` | Read registry ID and pack tag for quart sample 0 through 63 in a physical page. | `uvec2 pair=pageBiome(page,quart);` |
| `uvec2 worldBiome(ivec3 p)` | `world.cells` | Read the biome on the 4-block grid. Outside returns UINT_MAX and zero. | `uint label=worldBiome(p).y;` |
| `uint worldSectionRevision(ivec3 p)` | `world.cells` | Get the cell's section revision, zero outside. | `uint stamp=worldSectionRevision(p);` |
| `uint worldChangeCount()` | `world.cells` | Count near section replacements this frame. | `uint n=worldChangeCount();` |
| `ivec3 worldChangedSection(uint i)` | `world.cells` | Read a changed section's block origin relative to the window. Includes invalidations. | `ivec3 base=worldChangedSection(i);` |
| `bool worldSectionResident(ivec3 p)` | `world.cells` | Check whether the containing section is resident. | `bool ok=worldSectionResident(p);` |
| `bool worldSectionChanged(ivec3 p,uint previous)` | `world.cells` | Compare section revision to a saved value. Also check worldGeneration. | `bool dirty=worldSectionChanged(p,stamp);` |
| `bool worldResident(uvec2 cell)` | `cell` | Test residency before treating a cell as air or reading state data. | `if (!worldResident(c)) return;` |
| `uint worldState(uvec2 cell)` | `cell` | Get the state handle of a resident cell. | `uint id=worldState(c);` |
| `float worldSkyLight(uvec2 cell)` | `cell` | Return vanilla sky light normalized to [0,1]. | `float sky=worldSkyLight(c);` |
| `float worldVanillaEmission(uvec2 cell)` | `cell` | Return vanilla self-emission divided by 15, before pack power adjustments. | `float e=worldVanillaEmission(c);` |
| `bool stateHas(uint id,uint flags)` | `world.states` | Test the requested state flag. | `bool leafAir=stateHas(id,STATE_AIR);` |
| `uint worldMaterial(uvec2 cell)` | `world.states` | Read the matching pack material ID. | `uint mat=worldMaterial(c);` |
| `float modelPower(uint id)` | `world.states` | Read the rule's power multiplier for a state handle. | `float e=modelPower(id);` |
| `float worldPower(uvec2 cell)` | `world.states` | Read material power for a resident cell. Apply your own radiometric model. | `float e=worldPower(c);` |
| `float modelAttribute(uint id,int column)` | `world.states + defaults` | Read an attribute column from a state. | `float x=modelAttribute(id,KV_ATTR_ROUGH);` |
| `float worldAttribute(uvec2 v,int column)` | `world.states + defaults` | Read a scalar material attribute from a resident cell. | `float leaf=worldAttribute(c,KV_ATTR_LEAF);` |
| `float worldFaceAttribute(uvec2 v,int face,int column)` | `world.states + defaults` | Read a face override. Indices run down, up, north, south, west, east. | `float x=worldFaceAttribute(c,1,KV_ATTR_ROUGH);` |
| `vec3 geometryPosition(uint word)` | `world.geometry` | Decode a position from a geometry word address. | `vec3 v=geometryPosition(word);` |
| `uvec4 geometryData(uint word)` | `world.geometry` | Read four adjacent raw geometry words. | `uvec4 data=geometryData(word);` |
| `BlockBounds stateBounds(uvec2 range,uint i)` | `world.geometry` | Load local lower and upper bounds from a shape range. | `BlockBounds box=stateBounds(worldStates[id].shapes.xy,i);` |
| `uint stateQuad(uint id,uint i)` | `world.geometry` | Compute the word address of a baked quad by state and local index. | `uint q=stateQuad(id,i);` |
| `vec3 quadPosition(uint q,uint i)` | `world.geometry` | Read a local corner position from a baked quad. | `vec3 v=quadPosition(q,0u);` |
| `vec2 quadUv(uint q,uint i)` | `world.geometry` | Read a corner's atlas UV. | `vec2 uv=quadUv(q,0u);` |
| `vec4 quadSprite(uint q)` | `world.geometry` | Return the quad's sprite rectangle. | `vec4 rect=quadSprite(q);` |
| `uvec4 quadFace(uint q)` | `world.geometry` | Return normal, cull face (6 for none), tint index and packed color. | `uvec4 face=quadFace(q);` |
| `uvec2 quadColor(uint q)` | `world.geometry` | Return sprite mean and group. | `uvec2 color=quadColor(q);` |
| `int worldTakeBit(inout uvec2 mask)` | `nonempty uvec2` | Remove one set bit from a nonempty XZY mask and return its index. | `int k=worldTakeBit(mask);` |
| `ivec3 worldOffset4(int k)` | `index 0..63` | Convert the bit index of a 4 cubed cell mask to an XYZ offset. | `ivec3 delta=worldOffset4(k);` |
| `ivec2 worldPrecipitation(ivec2 cell)` | `world.precipitation` | Read relative precipitation height and kind at local XZ. Zero outside. | `ivec2 h=worldPrecipitation(p.xz);` |
| `uint regionChangeCount()` | `world.region` | Count replacement and removal records for this update. | `uint n=regionChangeCount();` |
| `ivec3 regionMinimum()` | `world.region` | Get the absolute minimum section coordinate of the region. | `ivec3 base=regionMinimum();` |
| `int regionSlot(ivec3 section)` | `world.region` | Wrap an absolute section into the stable region ring, including negative coordinates. | `int slot=regionSlot(section);` |
| `RegionChange regionChange(uint i)` | `world.region` | Read a transient update record by change index. | `RegionChange c=regionChange(i);` |
| `bool regionPresent(RegionChange c)` | `world.region` | Return false when the destination slot must be invalidated. | `if (!regionPresent(c)) return;` |
| `uint regionState(RegionChange c,uint cell)` | `world.region` | Decode the state of one cell from a present replacement. | `uint id=regionState(c,index);` |
| `uvec2 regionBiome(RegionChange c,uint quart)` | `world.region` | Decode a biome quart from a present replacement. | `uvec2 b=regionBiome(c,quart);` |
