# Game queries

**Location**  `frame.queries`\
**Value**  A map from local names to supported game paths. The loader samples them before the scene draws.

```json
{
  "queries": {
    "medium": "camera.medium",
    "sky": "camera.skyLight",
    "block": "camera.blockLight",
    "flash": "world.lightningFlash"
  },
  "parameters": [
    "medium",
    "sky/15",
    "block/15",
    "flash"
  ]
}
```

With a `pack.parameters` import named `controls`, the following function can run in a graph shader.

```glsl
layout(std140,binding=KV_BIND_CONTROLS) uniform Controls { vec4 state; };
bool underwater() { return int(state.x) == 1; }
```

## Camera and environment

| Path | Values |
| --- | --- |
| `camera.medium` | 0 none, 1 water, 2 lava, 3 powder snow, 4 atmospheric fog |
| `camera.firstPerson` | 1 for first person, otherwise 0 |
| `camera.skyLight`, `camera.blockLight` | Game light levels at the eye, 0 through 15 |
| `camera.fogColor.r`, `.g`, `.b` | Three separate fog color components |
| `camera.skyColor.r`, `.g`, `.b` | Three separate sky probe components |
| `camera.biome`, `player.biome` | Pack-defined biome tag at the eye or the player's feet |
| `biome.precipitation` | 0 none, 1 rain, 2 snow |
| `weather.radius` | Game precipitation column radius in blocks |
| `options.particles` | 0 minimal, 1 decreased, 2 all |

Write the **full** path for every component. For example, the green fog component is `camera.fogColor.g`.

## Player

| Path | Values |
| --- | --- |
| `player.mainHand.blockLight`, `player.offHand.blockLight` | Held block's emitted light level, 0 through 15 |
| `player.brightness` | Brightness from the game's lightmap state |
| `player.nightVision`, `player.darkness`, `player.blindness`, `player.nausea` | Current effect intensity or scale |
| `player.hurt` | Remaining hurt time in ticks |

For the position and color of a moving emitter, use [dynamic lights](../world/lights.md). A light level alone cannot locate it.

## Time and weather

| Path | Values |
| --- | --- |
| `world.ticks`, `world.time` | World tick count and time of day. Reduce a long-running clock to a phase before conversion to float |
| `world.moonPhase`, `world.moonAngle` | Phase index and moon angle in radians |
| `world.thunder` | Storm intensity from 0 to 1 |
| `world.lightningFlash` | 1 while the lightning flash timer is active |

A storm may last minutes without a flash. Branch on `world.lightningFlash` to brighten the sky for the strike. The built-in expressions `daylight`, `nether` and `end` describe dimension properties. `daylight` remains true under an Overworld night sky. For direct sun intensity, use the solar angle or your own sky model.
