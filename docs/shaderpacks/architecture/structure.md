# Pack structure

Kavora discovers a directory, a `.zip` or a `.kavora` archive in the active profile's `shaderpacks/` folder. For all three, the entry point must be **`kavora/pack.json` at the root**. If you zip the folder that contains `kavora/`, check the first path in the archive. `Amber/kavora/pack.json` is one level too deep.

## Files and their responsibilities

```text
Amber/
├── kavora/
│   ├── pack.json                 entry point
│   ├── resources.json            imports, images, textures, buffers and outputs
│   ├── passes.json               ordered operations
│   ├── frame.json                game state, expressions and parameter layout
│   ├── options.json              settings, pages and presets
│   ├── scene.json                game draw programs and additional attachments
│   ├── surfaces.json             terrain face tags
│   ├── materials.json            world block state properties
│   ├── lang/en_us.json           labels and tooltips
│   ├── data/noise.bin            raw texture data
│   └── programs/
│       ├── common.glsl
│       ├── terrain.vsh
│       ├── terrain.fsh
│       ├── light.comp
│       └── display.comp
├── shaders/                      optional, for another loader
└── LICENSE
```

Only the entry point, its resource and graph files, and the shaders they use are needed for a simple compute pack. Names like `resources.json` are conventions. Paths in the manifest let you organize the files into subdirectories. Use UTF-8, forward slashes and case-sensitive names. Keep asset references inside the pack.

## How the files connect

The following manifest shows where each optional file is selected. The scene file selects `surfaces.json` separately. Omit a property if you don't supply its file.

```json
{
  "api": 8,
  "id": "amber",
  "name": "Amber",
  "resources": "resources.json",
  "graph": "passes.json",
  "scene": "scene.json",
  "frame": "frame.json",
  "options": "options.json",
  "prelude": "common.glsl",
  "sections": {
    "x": 6,
    "y": 4,
    "z": 6
  },
  "blockMaterials": "materials.json"
}
```

| Declared in | What the loader does | What the shader author does |
| --- | --- | --- |
| `pack.json` | Identifies the pack and follows its paths. | Choose features, scene capture scope and assets. See [manifest](../reference/pack/pack-json.md). |
| `resources` | Maps named host inputs to bindings and allocates pack-owned resources. | Match the descriptor type, number, dimensions and format in the program. |
| `graph` | Runs the operations in array order. | Name specific programs, specify work sizes and order every producer before its consumer. |
| `frame` | Evaluates scalar expressions at defined times each frame. | Lay out values in the same order as the GLSL uniform block. |
| `options` | Builds the menu and stores the player's choices. | Use option keys in expressions. Translate the labels in `lang/`. |
| `scene` | Supplies programs for specific game draws, attachments, attributes and named samplers. | Provide matching vertex and fragment stages. Keep terrain and actor interfaces distinct. |
| `scene.surfaces` | Adds a compact classification to terrain vertices. | Decode five tag bits from the material field. |
| `blockMaterials` | Classifies states in the world snapshot and adds fields. | Import world data and query the state of a resident cell. |
| `host` | Disables the stock effects the pack takes over. | Draw or deliberately omit each claimed effect. |

## Path resolution

A manifest path like `"graph":"pipeline/main.json"` opens `kavora/pipeline/main.json`. A pass in that file with `"compute":"lighting/direct.comp"` still opens `kavora/programs/lighting/direct.comp`. Inside that program, `#include "lib/brdf.glsl"` resolves to `kavora/programs/lib/brdf.glsl`. The `api/` include prefix selects a public header shipped with the loader.

Moving the graph file therefore does not require rewriting shader paths. A second `shaders/` tree in the same ZIP can serve Iris. It cannot supply a missing file in Kavora's `programs/` tree.

## What happens on reload

The loader parses the manifest, validates the resources and stage schedule, builds shader variants, compiles the selected programs and links their reflected bindings. Actual image dimensions and device limits also matter during allocation. A successful compile doesn't establish that a pass ran, or that every pixel was initialized.

Press **R** after editing a selected pack. Check `logs/latest.log` for the selected pack ID, file and the first failed program. In a checkout you can run `.\dev.ps1 checkPack '-Ppack=examples/shaderpacks/first-light'` without launching Minecraft. This uses representative scene variants. Use the game to verify vertex data, user settings, device features and the final image.
