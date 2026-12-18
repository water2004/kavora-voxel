# pack.json

**Location**  `kavora/pack.json` in a folder, `.kavora` archive or ZIP.\
**Read by**  The loader when a pack is selected or reloaded.

```json
{
  "api": 8,
  "id": "amber",
  "name": "Amber",
  "resources": "resources.json",
  "graph": "passes.json"
}
```

These are the five required properties. The loader expects the integer `8`, a stable ID matching `[a-z0-9_-]+`, a nonempty display name, the path to a resource object, and the path to an array of operations. Unknown keys in the manifest are rejected. Files are UTF-8 JSON. Write comments in GLSL or in separate documentation.

## Opting into an interface

Adding a file to the ZIP does not opt the pack into a feature. Put its path in the manifest. Then declare the resources the programs will consume.

| Optional property | Type | What becomes available |
| --- | --- | --- |
| `frame` | path | [Expressions](../uniforms/expressions.md), queries and two ordered parameter arrays. |
| `options` | path | [Menu choices](settings.md) as scalar expression names. |
| `prelude` | program path | Source inserted before each graph compute program. |
| `scene` | path | [Game draw programs](../programs/scene-programs.md), scene attachments and layer scheduling. |
| `host` | object | [Ownership of effects](effects.md) and terrain visibility policy. |
| `sections` | object | Dimensions for the near world window. Import [world.cells](../world/cells.md) to read it. |
| `region` | object | Dimensions of a larger incremental window. Pair it with `world.region` and `world.states`. |
| `blockMaterials` | path | Block state rules, emission properties and per-face attributes. |
| `actorRadius` | number | Nonnegative actor capture distance in blocks. A nonzero radius requires `scene.actors`. |
| `modelTextures` | string array | Original sampler names to retain in the actor or hand stream. |
| `biomes` | rule array | Numeric classifications used by camera and player queries. |
| `jitter` | array of pairs | Finite offsets in render pixels. The default is an empty sequence. |

For example, this declaration makes the world grid and its dimensions available to a pack. The image from the first example still determines the visible output unless the program changes it.

```json
{
  "api": 8,
  "id": "amber",
  "name": "Amber",
  "resources": "resources.json",
  "graph": "passes.json",
  "sections": {
    "x": 6,
    "y": 4,
    "z": 6
  },
  "blockMaterials": "materials.json"
}
```

Add `world.cells` and `world.states` to `resources.imports`, then include `api/world.glsl` in the program that reads them. The dimensions are in **sections**, so this window spans 96 × 64 × 96 blocks. See [read a block property](../../how-to/materials.md) for the complete path.

## Omitted features

A post-processing pack can leave all optional properties out. The game keeps drawing its usual effects. A missing scene declaration means there are no pack-defined scene targets, no opaque snapshots, and no scene markers in the graph. Leaving out `frame` also means there's no parameter block to import. [Pack structure](../../architecture/structure.md) explains how each path resolves.
