# Keep rain off walls and indoor floors

A depth test can tell you that a pixel belongs to a surface. It cannot tell you whether it is a floor, whether it belongs to an entity or whether the roof above it stops the rain. Separate those decisions. This example adds a rain mask to [Afterglow 6](../downloads/afterglow-6.zip).

## 1. Restrict the effect to terrain

In `kavora/programs/light.comp`, find the branch that tests `surface.a > .5`. The opaque terrain program wrote that alpha value to the `surface` attachment. Keep the effect inside this branch. A pure post-process without an extra attachment can approximate orientation from depth neighbors, but two unrelated objects can meet in that neighborhood.

For a more precise slope mask, supply a world normal from the scene. The following exercise uses flat, full-height blocks. Thin leaves, steps and sloped surfaces need a different decision.

## 2. Ask for a rain height

In `kavora/resources.json` add a new member inside `imports` next to `cells`. Binding 38 is unused in the lesson pack.

```json
{
  "weatherColumns": {
    "source": "world.precipitation",
    "binding": 38
  }
}
```

The manifest already defines `sections` and the shader already includes `api/world.glsl`. The new import enables `worldPrecipitation`. Its input is local XZ in blocks. It returns the first open height relative to the window in `.x` and a precipitation class in `.y`. A class of one means rain.

## 3. Check a top face

In `light.comp` immediately after the line computing `pos = viewEye + relative`, insert this code. A point on a flat block top has a Y very close to the next integer. Step down a little before choosing its owning cell.

```glsl
ivec3 ground = ivec3(floor(pos - vec3(0.0, 0.02, 0.0)));
float topY = float(ground.y + 1);
bool nearTop = abs(pos.y - topY) < 0.02;
ivec2 weather = worldPrecipitation(ground.xz);
bool exposed = weather.y == 1 && ground.y + 1 >= weather.x;
if (nearTop && exposed && worldResident(worldCell(ground))) {
    c *= mix(vec3(1.0), vec3(0.55, 0.64, 0.74), rain);
}
```

Stand in a doorway during rain. The exposed paving should darken while the floor under the roof stays dry. In snow the mask should remain off. A narrow band on a wall near a block edge is a known limitation of this height-only test. A captured geometric normal lets you replace `nearTop` with `normal.y > 0.95`. For overhangs or exact material boundaries, retain the surface identity and test local geometry.

## 4. Separate exposure and drying

The height test decides where rain falls now. A new roof will remove the effect immediately. To retain water under a newly placed roof, maintain a per-surface history instead of multiplying the instantaneous mask by global [wetness](wetness.md). This distinction matters when you turn a weather demo into a persistent simulation.
