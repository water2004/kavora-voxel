# Uniforms and expressions

Kavora has two places to compute a value. A **frame expression** runs on the CPU, once at a particular point in the frame. A **GLSL expression** runs on the GPU for a vertex, fragment or compute invocation. You choose which frame values cross that boundary and how to group them.

| I need… | Use | Shader declaration |
| --- | --- | --- |
| View matrices, resolution, jitter | [`frame.camera`](camera.md) | `std140` block containing `api/camera.glsl` |
| The same animation clock on terrain and hands | `frame.sceneParameters` | Named `SceneParameters` block |
| Several settings shared by graph passes | `frame.parameters` and `pack.parameters` | Pack-defined `std140` block |
| Game facts such as eye medium | [`frame.queries`](queries.md) | Send the result through one of the blocks |
| A direction that differs between blur passes | [`push`](push.md) | `layout(push_constant)` block |
| A value that changes slowly over time | [`state` and `shared`](expressions.md) | Send the updated scalar through a block |

## Supply four values to a graph shader

Add `"frame":"frame.json"` to [pack.json](../pack/pack-json.md). In that file choose the order of your values.

```json
{
  "queries": {
    "flash": "world.lightningFlash"
  },
  "parameters": [
    "rain",
    "flash",
    "wallSeconds",
    "daylight"
  ]
}
```

In your resources file choose a binding for the block.

```json
{
  "imports": {
    "controls": {
      "binding": 6,
      "source": "pack.parameters"
    }
  }
}
```

Declare this block in a graph program or a shared prelude.

```glsl
layout(std140,binding=KV_BIND_CONTROLS) uniform Controls {
    vec4 weather;
};

float skyGain() {
    return (1.0 - 0.35 * weather.x) + 0.6 * weather.y;
}
```

`weather.x` receives rain. `weather.y` receives the lightning flag as a float. The loader writes 32-bit floats in the order specified, including boolean and integer values. Use a multiple of four elements. For a fifth value, start a second `vec4` and supply its three remaining components.

## Supply a value before the graph runs

For a vertex animation, change the frame declaration to a four-element `sceneParameters` array. In the game vertex program, use the block name below with no numeric binding.

In `kavora/frame.json`, include this member.

```json
{
  "sceneParameters": [
    "wallSeconds",
    "rain",
    "daylight",
    "0"
  ]
}
```

```glsl
layout(std140) uniform SceneParameters { vec4 weather; };
float windOffset() { return sin(weather.x * 1.3) * (0.04 + 0.08 * weather.y); }
```

Call `windOffset()` inside the vertex function. For graph access to that same early block, explicitly import `pack.sceneParameters` and use the resulting binding. The later `parameters` block can depend on captures and history validity. It cannot feed a draw that already happened.

See the [frame declaration](../../../../examples/shaderpacks/layers/kavora/frame.json) and [terrain fragment shader](../../../../examples/shaderpacks/layers/kavora/programs/terrain.fsh) side by side.
