# Terrain and model vertices

**Available in**  Graph shaders. Use [scene attributes](../attributes/attributes.md) for vertex inputs during game draws.\
**Headers**  [terrain.glsl](../../../../src/main/resources/voxel/api/terrain.glsl), [actors.glsl](../../../../src/main/resources/voxel/api/actors.glsl) and [model_textures.glsl](../../../../src/main/resources/voxel/api/model_textures.glsl).

## Draw resident terrain

```json
{
  "imports": {
    "camera": {
      "source": "frame.camera",
      "binding": 2
    },
    "land": {
      "source": "terrain.mesh",
      "binding": 35
    },
    "atlas": {
      "source": "game.blocks",
      "binding": 36
    }
  }
}
```

For a four-vertex triangle strip use four vertices per instance and `terrainSlots` instances on a [graphics program](../programs/graphics.md). Declare the camera block and include `api/terrain.glsl`. In the vertex shader, choose the quad by instance.

```glsl
gl_Position = vec4(0.0, 0.0, -1.0, 1.0);
uint slot = uint(gl_InstanceIndex);
ivec3 section;
uint layer;
if (!terrainQuad(slot, section, layer)) return;
uint corner = uint(gl_VertexIndex);
TerrainVertex v = terrainVertex(slot, corner ^ (corner >> 1u));
vec3 relative = vec3(section * 16 - viewOrigin) + v.position - viewEye;
gl_Position = vp * vec4(relative, 1.0);
```

`terrainSlots` includes padding. The first line clips invalid instances. The corner expression visits 0, 1, 3, 2 for the strip. Test `layer` and pass `v.uv` to the fragment stage for cutout handling. Replacing `vp` with a light projection produces a view from the sun.

## Process only updates

Import `terrain.changes` if you maintain another representation. For each index below `meshChanges`, use `meshChange(i)`. Erase the previous section on removal. Otherwise sum the three layer counts and read `meshVertex(change.first + localQuad, corner)`. A present section can contain zero faces. Rebuild on a change in `meshGeneration`. `meshQuads` counts updated faces, so it cannot bound a full resident draw.

## Read model triangles

Import `scene.actors`. A positive `actorRadius` in the manifest requests extra capture near the camera. Include `api/actors.glsl`. For a known valid draw index `i` and local triangle index `t`, use the stream's topology helper.

```glsl
ActorDraw d = actorDraw(i);
uvec3 ids = triangleVertices(d, t);
ActorVertex v = actorVertex(ids.x);
vec4 clip = vp * vec4(v.position, 1.0);
```

The vertex is already deformed and relative to the eye. Adding the section translation again makes shadows swim. Inspect `actorAttributes(d)` before reading an optional normal or UV. Inspect draw flags before admitting outlines, secondary layers or blended geometry to a shadow pass.

For hands import `scene.hands`. Use `handDraw`, `handVertex` and `handVP`. Reusing `vp` changes hand scale and position.

## Sample the original texture

Add the `modelTextures` array to the manifest. Read `actorTexture(i,KV_TEXTURE_Sampler0)` and pass the result as a flat unsigned varying. In the fragment stage include `api/model_textures.glsl` and call `modelSampleLod(handle,uv,0.0,vec4(1.0))`. A missing handle or unavailable indexing returns your fallback. Opaque white is a deliberate fallback for a simple shadow mask. Handles are frame-local. Descriptor set 1 is reserved.

The manifest entry requests the base texture channel by name.

```json
{
  "modelTextures": [
    "Sampler0"
  ]
}
```

The [complete vertex program](../../../../examples/course/kavora/programs/sun.vert) shows how to find a draw from a global triangle index. The [fragment program](../../../../examples/course/kavora/programs/sun.frag) shares one alpha test between the two paths.
