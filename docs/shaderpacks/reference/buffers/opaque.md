# opaque.color and opaque.depth

```glsl
layout(binding=KV_BIND_BASE) uniform sampler2D base;
layout(binding=KV_BIND_BASE_Z) uniform sampler2D baseZ;
```

**Available in**  Graph programs after the opaque capture. Requires a scene declaration.\
**Extent**  Render resolution. Color is filtered linearly. Depth is reversed and sampled with nearest filtering.

```json
{
  "imports": {
    "base": {
      "binding": 2,
      "source": "opaque.color"
    },
    "baseZ": {
      "binding": 3,
      "source": "opaque.depth"
    }
  }
}
```

The capture preserves the background before translucent terrain is drawn. If the main target now shows a river, this texture can still show the riverbed. A snapshot only records what the camera could see at capture time. Refraction cannot reveal a hidden wall behind a foreground rock.

## Reject foreground samples

Given the water's window depth `waterZ`, a perturbed coordinate `bent` and the original `uv`, test the candidate before sampling. This avoids drawing an object on the bank inside the water.

```glsl
bool inside = all(greaterThanEqual(bent, vec2(0))) &&
              all(lessThan(bent, vec2(1)));
float z = textureLod(baseZ, bent, 0.0).r;
bool behind = z > 0.0 && z < waterZ;
vec3 bed = textureLod(base, inside && behind ? bent : uv, 0.0).rgb;
```

The inequality assumes both depths use the same projection. A hand has its own projection. A background pixel at zero depth needs a sky or deep-water policy.

## Other captures

`forward.color` and `forward.depth` expose the separated forward layer when the pack owns `layer.forward`. Both use nearest filtering. Composite the covered samples once. The pack also owns the decision about depth ordering. See [game effects](../pack/effects.md).

A graph import does not create a sampler on a game material. To let water's own fragment program use a lit background, publish a graph result through a [scene sampler](../../how-to/riverbed.md).
