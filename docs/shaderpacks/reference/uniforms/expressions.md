# Frame expressions

**Location**  The JSON file selected by `pack.frame`, plus expression fields in resource and graph declarations.\
**Result**  One scalar. Expressions evaluate in double precision. Zero is false.

## When an expression can run

| Point in a frame | What becomes available | What you can decide |
| --- | --- | --- |
| Before world extraction | Options, `device` aliases, `daylight`, `nether`, `end`, `worldPages`, `regionPages` | Whether an input needs capture |
| Before scene draws | Clock, camera, weather, [queries](queries.md), early state, `shared` | `sceneParameters`, image `size` and `when` |
| After capture | Geometry counts, available captures, history validity, `variables` | `parameters`, buffer sizes and work counts |
| While executing the graph | Results of earlier `store` operations and acceleration builds | Per-operation `when`, `push`, `work` |
| On successful submission | Published histories and committed state | What the next frame can read |

JSON property order cannot make a later value available earlier. In particular, the final count of actor vertices can size a buffer after capture but cannot size an early image.

## Names and operators

An identifier starts with a letter or underscore and continues with letters, digits or underscores. Reserve `prev.` for last frame's values. Use parentheses to make precedence explicit.

| Operation | Syntax |
| --- | --- |
| Arithmetic | `-x`, `+`, `-`, `*`, `/`, `%` |
| Comparison and logic | `<`, `<=`, `>`, `>=`, `==`, `!=`, `!`, `&&`, `\|\|` |
| Choose one value | `rain > 0 ? 1 : 0` |
| Functions | `abs`, `ceil`, `floor`, `sin`, `cos`, `sqrt`, `min`, `max`, `rem`, `pow`, `atan2` |

Use `min(1,max(0,x))` for saturation. `rem` is IEEE remainder. No vector or sampler types exist here. Group scalar results into a [uniform block](uniforms.md) before using them in the shader.

## Remember a value

```json
{
  "state": {
    "wet": "rain"
  },
  "shared": {
    "halfLife": "rain > prev.wet ? 12 : 45",
    "wet": "rain + (prev.wet - rain) * pow(0.5, gameDelta / halfLife)"
  },
  "variables": {
    "canReuse": "hasPrevious && !mediumChanged"
  },
  "parameters": [
    "wet",
    "canReuse",
    "rain",
    "wallDelta"
  ]
}
```

`state.wet` sets the initial value. `prev.wet` reads the committed value. The same name in `shared` defines the updated value. It can feed both early and late consumers. Expressions in a group may refer to each other as long as they form no cycles. `variables` is the late equivalent. See [wet surfaces](../../how-to/wetness.md) for the reason to use two half-lives.

For a value that changes only on a successful operation, initialize a separate state such as `"lastBuilt":"-1"`. Give the operation a `store` field. A later operation can read the updated name. Already evaluated variables and uniform blocks keep their earlier values.

On the operation that rebuilds the cache, add this member.

```json
{
  "store": {
    "lastBuilt": "voxelEpoch"
  }
}
```

## Choose a clock

`seconds` follows game time. `gameDelta` is the nonnegative time step in seconds and starts at zero. Use it to freeze simulation while paused. `wallSeconds` and `wallDelta` are suitable for real-time animation. `sunAngle` is in radians. `solarTurn` is a wrapped signed angular change and `sunTravel` its magnitude. `rain` is current intensity. See [all named frame inputs](../endpoints.md) for geometry counts, discontinuities and runtime feature flags.
