# 15. Beyond the screen

Find the gold wall on the left, then look at the foreground directly below it. The wall is visible in **both** pictures. A reflected ray can still need a part of that wall hidden from the camera. It can also run behind a different object on the way there.

![Before · Screen hits and sky](../images/foil-screen.png)

![After · Screen hits, block traversal and sky](../images/foil-world.png)

In the offline reader, drag the divider or focus it and use the arrow keys. The links below the picture open each full-size frame. Both captures use the same camera. The rain is moving between frames. Compare the extent of the gold reflection on the left and the green reflection towards the right. We'll fill the missing parts using blocks from the nearby world. The second image still lacks fine texture on some reflected faces. You'll see why when we choose the color of a hit.

Continue in your editable pack, or extract [Afterglow 14](../downloads/afterglow-14.zip) and work inside `kavora/`.

## 1. Separate geometry from color

Open `resources.json`. Import the geometric records for block states and add a top-level `buffers` array next to `images`. This is the first buffer we allocate ourselves.

```json
{
  "imports": {
    "shapes": {
      "source": "world.geometry",
      "binding": 44
    }
  },
  "buffers": [
    {
      "binding": 45,
      "bytes": "max(1,stateCount)*16"
    }
  ]
}
```

We have three kinds of index now. `worldCell` identifies the contents of a location. `worldState` gives a compact state index shared by many blocks. A range in that state's geometry record points at a list of boxes. Only the last step needs `world.geometry`.

We could decode the color of a state at every hit. Instead, reserve one `vec4` per state. The first three components store a representative color in linear light. The fourth holds an emission weight. In `std430` this array has a stride of 16 bytes. `max(1,stateCount)` keeps the allocation nonempty during startup.

## 2. Build the palette only when its inputs change

Create `programs/palette.comp`.

```glsl
#include "api/world.glsl"
layout(std430, binding=45) writeonly buffer Colors { vec4 palette[]; };

void main() {
    uint id = gl_WorkGroupID.x * 64u + gl_LocalInvocationIndex;
    if (id >= uint(worldStates.length())) return;
    BlockStateData state = worldStates[id];
    float emission = float(state.identity.w) / 15.0;
    uint packedColor = state.color.x == ~0u ? state.color.z : state.color.x;
    if (emission > 0.0 && state.rule.y != ~0u) packedColor = state.rule.y;
    vec3 tint = unpackUnorm4x8(packedColor).rgb;
    palette[id] = vec4(linearize(tint), emission * modelPower(id));
}
```

The shared prelude launches 8 × 8 threads per workgroup. `gl_LocalInvocationIndex` flattens them into a number from 0 to 63. Combining that number with the X group index gives one invocation per state. The length check handles the rounded final group.

`~0u` marks an absent packed color. The first choice falls back to another state color. A light-emitting state can then use the rule color you entered for lanterns in [lesson 12](12-shelter.md). The API supplies packed bytes in the order expected by `unpackUnorm4x8`.

In `passes.json` insert this object between `drops` and `light`.

```json
{
  "name": "palette",
  "program": {
    "stages": {
      "compute": "palette.comp"
    }
  },
  "work": [
    "stateCount/64"
  ],
  "changes": [
    "worldGeneration",
    "stateCount"
  ]
}
```

The table can grow when the world reveals a new state. It can also be replaced by a different world with exactly the same number of entries. `changes` tracks both values. Walking past another copy of an existing block need not rebuild the palette. If you later bake sunlight into the palette, revisit the inputs that trigger this operation.

## 3. Test only the segment inside a cell

Create `programs/trace.glsl`. Start with the matching read-only declaration of buffer 45 and a shape test.

```glsl
layout(std430, binding=45) readonly buffer Colors { vec4 palette[]; };

bool hitsShape(uint id, vec3 localStart, vec3 inv, float lo, float hi) {
    if (stateHas(id, STATE_AIR)) return false;
    if (stateHas(id, STATE_SOLID_RENDER)) return true;
    uvec2 range = worldStates[id].shapes.xy;
    for (uint i = 0u; i < range.y; ++i) {
        BlockBounds box = stateBounds(range, i);
        vec3 a = (box.lo - localStart) * inv;
        vec3 b = (box.hi - localStart) * inv;
        vec3 enter = min(a, b), leave = max(a, b);
        float front = max(lo, max(enter.x, max(enter.y, enter.z)));
        float back = min(hi, min(leave.x, min(leave.y, leave.z)));
        if (back > front) return true;
    }
    return false;
}
```

For a full block, entering the cell is sufficient. For a partial block, `shapes.xy` selects the outline boxes. The other pair in the record describes collision. The two sets can differ. Neither reconstructs every textured triangle of a model.

Imagine a ray going through the empty upper half of a bottom slab. For each box we calculate an interval on X, Y and Z. The latest entry and earliest exit must overlap, and that overlap must fall between `lo` and `hi`, the distances at which the ray enters and leaves this cell. The slab's Y interval fails that test. The ray continues.

## 4. Walk from boundary to boundary

Append the following function to `trace.glsl`.

```glsl
vec3 worldReflection(vec3 start, vec3 r, vec3 sky) {
    ivec3 cell = ivec3(floor(start));
    ivec3 stepDir = ivec3(mix(vec3(-1.0), vec3(1.0), greaterThanEqual(r, vec3(0.0))));
    vec3 inv = vec3(stepDir) / max(abs(r), vec3(1e-6));
    vec3 first = vec3(cell + max(stepDir, ivec3(0)));
    vec3 next = (first - start) * inv;
    float entry = 0.0;
    while (entry < 24.0) {
        uvec2 block = worldCell(cell);
        if (!worldResident(block)) break;
        float exitT = min(next.x, min(next.y, next.z));
        uint id = worldState(block);
        if (exitT > entry && hitsShape(id, start - vec3(cell), inv, entry, min(exitT, 24.0))) {
            vec4 m = palette[id];
            float ambient = 0.12 + 0.55 * smoothstep(-0.18, 0.3, sunXY.y);
            vec3 hit = m.rgb * (ambient + 3.5 * m.a);
            return mix(hit, sky, smoothstep(14.0, 24.0, entry));
        }
        // Move all tied axes at a corner. Every crossed plane advances.
        ivec3 axes = ivec3(lessThanEqual(next, vec3(exitT)));
        cell += axes * stepDir;
        next += vec3(axes) * abs(inv);
        entry = exitT;
    }
    return sky;
}
```

This is a grid traversal known as DDA. Think of `next` as three appointments along the ray. If the values are 0.4, 1.2 and 0.7, the ray will cross an X plane first. We test the current cell up to distance 0.4, step in X and add the distance to the next X plane. When two distances tie, step both axes. A small lower bound on the absolute direction keeps a parallel ray from dividing by zero.

Stop when the next cell has no resident data. In this example a ray fades back to the sky from 14 to 24 blocks. Those numbers define a visual and traversal budget for this exercise. In a larger world window you can try a longer range, then measure the extra work in the misses.

A hit returns a palette color lit by a simple daylight term and its own emission. That is why the reflected wall can have the right silhouette and color while losing brick detail. An off-screen moving entity also has no entry in this block table.

## 5. Keep good screen hits

In `light.comp` add `#include "trace.glsl"` immediately after `#include "api/world.glsl"`. Inside the wet branch replace everything from `vec4 screen =` through the final assignment to `c` with this code.

```glsl
                vec4 screen = screenHit(start, r);
                vec3 fallback = skyReflection(r);
                if (screen.a < 1.0 && r.y > 0.0)
                    fallback = worldReflection(viewEye + start, r, fallback);
                vec3 reflection = mix(fallback, screen.rgb, screen.a);
                c = encode(mix(linearize(c), reflection, film.y * fresnel));
```

Screen projection uses `start` relative to the camera. Traversal uses `viewEye + start` in the world window. The direction needs no translation. When `screen.a` is one, we can skip the entire second trace. When it is zero, a miss in the world still leaves the sky as a valid color.

## 6. Check the two branches independently

Point the camera at the same puddle as in lesson 14. First force `screen.a = 0.0;` after `screenHit`. Gold, copper and green should survive as broad regions. Restore the original alpha. Next, temporarily remove both the `if (screen.a < 1.0 && r.y > 0.0)` line and its assignment to `fallback`. Leave the sky fallback in place. You should recover lesson 14. Restore both branches and slowly tilt down.

For a harder test, build a bottom slab in front of a bright block. Force the world branch again. If you see a full cube where the slab should be, check the choice of `shapes.xy` and the subtraction of `vec3(cell)` from the start. If the colors move a whole block when you walk, inspect the coordinate conversion before changing the box test.

[Block geometry](../reference/world/regions.md) · [Pack buffers](../reference/buffers/assets.md) · [Pass conditions](../reference/programs/control.md)

[Download Afterglow 15](../downloads/afterglow-15.zip) · [Next → Water that stays put](16-reservoir.md)
