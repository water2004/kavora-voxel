# Give leaves a custom material property

Suppose the evening light should warm leaves without warming grass. Both can be tinted green, so color alone cannot tell them apart. We will classify the block once and read the classification at the shaded point.

## 1. Define the property

In `kavora/pack.json` add `"blockMaterials":"materials.json"` next to the resource path. Create `kavora/materials.json`.

```json
{
  "defaults": {
    "leaf": 0
  },
  "rules": [
    {
      "blocks": [
        "#minecraft:leaves"
      ],
      "id": 2,
      "attributes": {
        "leaf": 1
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
    }
  ]
}
```

The default creates a scalar column. The tag matches all members of the leaves tag, including modded blocks that join it. `id` is a number chosen by this pack. The emission colors are overrides for a shader interpreting those records. These rules do not draw a light.

## 2. Look up a resident block

Add the [near window and imports](../reference/world/cells.md). In a graph shader include `api/world.glsl` after the camera declaration. Use an integer position measured from the window's minimum block.

```glsl
uvec2 cell = worldCell(p);
if (worldResident(cell)) {
    float leaf = worldAttribute(cell, KV_ATTR_LEAF);
    rgb += leaf * skyLight * vec3(0.12, 0.09, 0.01);
}
```

`KV_ATTR_LEAF` is the generated column index. The same query returns zero for stone because of the default. A custom face override such as the following leaf rule changes `worldFaceAttribute(cell,1,KV_ATTR_LEAF)` for the upper face. The block-wide accessor still returns the rule's base value.

Replace the first item of `rules` with this object.

```json
{
  "blocks": [
    "#minecraft:leaves"
  ],
  "id": 2,
  "attributes": {
    "leaf": 1
  },
  "faces": {
    "up": {
      "leaf": 0.5
    }
  }
}
```

## 3. Check the classifier

Temporarily show `vec3(leaf)`. Leaves should turn white. If foliage at the far edge of the window loses the effect, inspect `worldResident` separately. For a hard material boundary on the rendered face, write an extra [scene attachment](../reference/buffers/attachments.md). Surface tags in `surfaces.json` are a different, compact classification and do not share IDs automatically.

[Download the complete leaf and torch example](../downloads/afterglow-6.zip). Its [lighting shader](../../../examples/course/kavora/programs/light.comp) limits this extra color to evening.
