# 12. Shelter and materials

Stand under the roof you built in [lesson 11](11-weather.md). Look at the open half of the street. If you used the rain level at the camera to decide which tiles were wet, the answer could change just by walking under the roof. The question belongs to each tile.

Continue in your editable pack, or extract [Afterglow 11](../downloads/afterglow-11.zip) and work inside `kavora/`. We'll give each pixel two values. **Dampness** darkens the surface. **Standing water** reflects the sky. A wet plank can have plenty of the first and very little of the second.

## 1. Give materials a capacity for water

Open `materials.json`. Add `pool` to `defaults` and set it to zero on leaves. Then add the plank, masonry, soil and lantern rules after the torch rules. Here is the complete file so you can check the nesting, especially `faces.up`.

```json
{
  "defaults": {
    "leaf": 0,
    "pool": 0.68
  },
  "rules": [
    {
      "blocks": [
        "#minecraft:leaves"
      ],
      "id": 2,
      "attributes": {
        "leaf": 1,
        "pool": 0
      }
    },
    {
      "blocks": [
        "torch"
      ],
      "id": 3,
      "emissionColor": "#ff9b45"
    },
    {
      "blocks": [
        "soul_torch"
      ],
      "id": 4,
      "emissionColor": "#57ceff"
    },
    {
      "blocks": [
        "#minecraft:planks"
      ],
      "id": 5,
      "attributes": {
        "pool": 0.16
      }
    },
    {
      "blocks": [
        "polished_andesite",
        "smooth_stone",
        "polished_blackstone",
        "stone_bricks"
      ],
      "id": 6,
      "attributes": {
        "pool": 0.5
      },
      "faces": {
        "up": {
          "pool": 1
        }
      }
    },
    {
      "blocks": [
        "grass_block",
        "dirt",
        "sand",
        "gravel"
      ],
      "id": 7,
      "attributes": {
        "pool": 0.05
      }
    },
    {
      "blocks": [
        "lantern"
      ],
      "id": 8,
      "emissionColor": "#ffad45"
    },
    {
      "blocks": [
        "soul_lantern"
      ],
      "id": 9,
      "emissionColor": "#44ecff"
    }
  ]
}
```

The numbers are choices for this street. A value of 1 allows a continuous film of water. The plank rule supplies 0.16. Stone bricks get 0.5 on the block and an override of 1 on the top face. The face override lets a future wall shader ask a different question of the same material. The lantern colors will be useful when we trace a reflection.

The loader makes the attribute name available as `KV_ATTR_POOL`. No shader has to know which numeric rule ID belongs to polished andesite. Try changing the plank coefficient here once the effect runs.

## 2. Import the top of each column

Add the following import in `resources.json` alongside `cells` and `states`.

```json
{
  "imports": {
    "fall": {
      "source": "world.precipitation",
      "binding": 39
    }
  }
}
```

The existing section window in `pack.json` supplies the coverage. The helper in `api/world.glsl` takes a horizontal coordinate in **that window**. Its return value has two integers. The first is the height at which falling weather has open air, relative to the window origin. The second classifies the precipitation. We'll accept rain, code 1. This map describes shelter even after you move the roof outside the picture.

Work through an example. A full floor block at local Y 8 has its top at 9. In the open the column can report 9, so the floor qualifies. Add a roof block at Y 12. The column can now report 13. The floor at 9 is below that height. The roof at 13 can get wet.

## 3. Locate the block underneath the pixel

Create `programs/rain.glsl` next to `light.comp`. Put this function in it.

```glsl
vec2 wetSurface(vec3 pos, vec4 face) {
    float up = face.g * 2.0 - 1.0;
    if (up < 0.98 || face.a <= 0.0 || outdoors == 0.0) return vec2(0.0);
    ivec3 g = ivec3(floor(pos - vec3(0.0, 0.02, 0.0)));
    uvec2 block = worldCell(g);
    if (!worldResident(block)) return vec2(0.0);
    ivec2 column = worldPrecipitation(g.xz);
    if (column.y != 1 || g.y + 1 < column.x) return vec2(0.0);

    vec3 margin = min(pos, vec3(worldExtent) - pos);
    float damp = face.a * smoothstep(0.0, 4.0, min(margin.x, min(margin.y, margin.z)));
    bool flatTop = abs(pos.y - float(g.y + 1)) < 0.025;
    bool solid = stateHas(worldState(block), STATE_SOLID_RENDER);
    float capacity = worldFaceAttribute(block, 1, KV_ATTR_POOL);
    return vec2(damp, flatTop && solid ? damp * capacity : 0.0);
}
```

A point on a full block's top has integer Y. Flooring that number selects the air just above the block. Subtracting 0.02 first steps inside the floor. We only do this on nearly horizontal, upward-facing surfaces. A wall would need a step along a different axis.

Read the rest in three passes.

1. Reject faces that cannot collect rain. Reject a missing cell before looking up its state. A position outside the loaded window carries no trustworthy information about shelter.
2. Compare the **top** of the selected block to the column height. Fade the result over the last four blocks of our window so a camera move cannot draw a sharp wet rectangle on distant terrain.
3. Let an upward-facing surface take a stain if it passed the face test, but only add standing water when the surface is near a full solid top. The face index 1 selects up. The numeric threshold is a tolerance for reconstructed positions.

## 4. Apply the two effects in the right order

Open `light.comp`. Insert `#include "rain.glsl"` immediately below `#include "api/world.glsl"`. Remove the `if (faceReady > 0.0 && outdoors > 0.0)` block from lesson 11, including its braces. Keep the lines that compute `sky` and `pos`. Immediately **after** `vec3 pos=viewEye+relative;` insert this code.

```glsl
            vec2 film = vec2(0.0);
            if (faceReady > 0.0) {
                film = wetSurface(pos, texelFetch(faceData, p, 0));
                vec3 stain = mix(vec3(1.0), vec3(0.38, 0.47, 0.56), film.x);
                c = encode(linearize(c) * stain);
            }
```

`relative` runs from the camera to the surface. `viewEye` places the camera in the window. Adding them gives `worldCell` what it expects. Adding the absolute Minecraft coordinate here would move the effect out of the window as soon as you leave spawn.

Keep the leaf tint, nearby light and shadow code. After the `#endif` for `COURSE_SHADOW`, still inside the surface branch, insert these four lines.

```glsl
            float edge = 1.0 - abs(kvViewRay(uv).y);
            float fresnel = 0.02 + 0.98 * pow(edge, 5.0);
            vec3 skyLight = vec3(0.22, 0.29, 0.42) * max(0.05, sunXY.y);
            c = encode(mix(linearize(c), skyLight, film.y * fresnel));
```

The view ray points nearly straight down when you look at your feet. Then `edge` is small and the water reflects roughly two percent at full capacity. Looking along the floor makes the fifth power rise quickly. This is the angular shape of Schlick's Fresnel approximation. For now the sky has one color. That makes testing the material easier.

## 5. Separate three failure cases

Start the rain. Compare the stripe under the roof to the stripe beyond it, then lower your view towards the far end of the street.

![Paving and timber at the edge of shelter during rain.](../images/rain-awning.png)

Temporarily replace the last four lines you inserted with the following diagnostic.

```glsl
c = vec3(film.x, film.y, 0.0);
```

- Black under the roof means both tests rejected the tile. Red on a damp plank and yellow on polished stone mean the material rule changed the second channel.
- If the open half stays black, check `column.y` in a rainy plains biome. A desert or a snowy hill can give a different precipitation class.
- If the roof edge moves when the camera moves, inspect `pos` before changing any height tolerances. If the whole floor stays red, check the spelling of `pool` and the two tests for a full top.

Restore the four lines. Break a hole in the roof, then fill it. The floor's response is abrupt. In [lesson 16](16-reservoir.md) we'll give the floor its own memory. First we need a way to see the water move.

See [cells and block states](../reference/world/cells.md) and the [material classification guide](../how-to/materials.md).

[Download Afterglow 12](../downloads/afterglow-12.zip) · [Next → Moving ripples](13-ripples.md)
