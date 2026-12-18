# World and geometry

A pixel tells you which surface won the depth test. It can't tell you whether a torch is behind the camera or whether a stair has an empty upper half. Choose a world input according to the question you want to ask.

| Question | Import | Representation |
| --- | --- | --- |
| What block is here? | [`world.cells` and `world.states`](cells.md) | Section window of resident cells and state metadata |
| What shape could this block have? | [`world.geometry`](regions.md) | Baked quads, outline and collision boxes |
| Which sections must my cache replace? | [`world.region`](regions.md) | Updates and removals in a larger ring |
| What actually drew this piece of terrain? | [`terrain.mesh`](meshes.md) | Resident, rendered terrain quads |
| Which meshes changed? | [`terrain.changes`](meshes.md) | Incremental mesh stream |
| Can I draw an entity from the sun's viewpoint? | [`scene.actors`](meshes.md) | Deformed vertices, draw records and material handles |
| Where is the first-person model? | [`scene.hands`](meshes.md) | Independent draw stream and projection |
| What lights move near a point? | [`scene.lights`](lights.md) | Spatial index of moving emitters |
| What lies beyond the main window? | [`terrain.octree`](../../guides/rendering/world.md) | Tagged multiscale pages in absolute coordinates |

## What a pack owns

The loader captures source data and decodes the game's representations. You choose which faces occlude light, how to represent glass, which samples to retain and when a history becomes invalid. A collision box answers a gameplay question. It can be a poor optical model of a fence, a cross-shaped flower or a hollow block.

For a small contact shadow, walk the near cells and refine selected hits. For a sun map, draw the actual mesh and test alpha using its UVs. For lighting cached in a larger volume, use the change stream and store your own reduced data. Each can use the same material rules.

## Addressing rules

Use [integer origins](../uniforms/camera.md) for block coordinates. Keep a **validity bit** with every cached page. An unloaded cell, a known air block and an empty slot in a padded mesh page require different decisions. Use [the coordinate guide](../../guides/rendering/world.md) when combining these representations.
