# Let wet surfaces dry gradually

A rain shower can end in a few seconds while a stone path stays dark for minutes. Use the current `rain` for falling drops and retain a second value for how wet the stone looks.

## Remember how wet the last frame was

In `kavora/pack.json` set `"frame":"frame.json"`. In `kavora/frame.json` add the following members. If you already have parameter arrays, **append** each new group of four and extend the corresponding shader block in the same order.

```json
{
  "state": {
    "wet": "rain"
  },
  "shared": {
    "halfLife": "rain > prev.wet ? 12 : 45",
    "wet": "rain + (prev.wet - rain) * pow(0.5, gameDelta / halfLife)"
  },
  "sceneParameters": [
    "rain",
    "wet",
    "wallSeconds",
    "0"
  ],
  "parameters": [
    "rain",
    "wet",
    "wallSeconds",
    "0"
  ]
}
```

Start at the current rain level so loading an already rainy world does not start a long transition. Every game second we retain a fraction of the gap to the new target. If rain stops at full wetness, 45 seconds later `wet` is 0.5 and 90 seconds later it is 0.25. This remains true when frame times vary. Adjust the half-lives to suit your material.

## Darken the albedo before lighting

In the terrain fragment shader declare `layout(std140) uniform SceneParameters { vec4 climate; };` above `main`. Inside `main`, apply the following to linear albedo. In this example the surface normal is in world axes.

```glsl
float puddle = climate.y * smoothstep(0.75, 0.98, normal.y);
albedo *= mix(vec3(1.0), vec3(0.60, 0.67, 0.73), puddle);
```

The slope mask keeps the effect off vertical faces. Add a sky visibility mask before using it in caves. For graph access, import `pack.parameters` under alias `controls` and declare `layout(std140,binding=KV_BIND_CONTROLS) uniform Controls { vec4 climate; };`. Remove the unused parameter array if you only need one consumer.

## Inspect the difference

Write `vec4(climate.x,climate.y,0,1)` to color for a moment. Start rain and watch the image turn red before yellow. Stop the rain. The remaining green fades slowly. If both channels change together, verify that the second expression reads `prev.wet` and that the state name exactly matches the updated value.
