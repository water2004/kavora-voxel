# Push constants

**Location**  `push` on a graph program operation.\
**Layout**  One 32-bit scalar per entry in array order. `i32` maps to `int`, `u32` to `uint`, `f32` to `float`.

```json
{
  "name": "blurHorizontal",
  "program": {
    "stages": {
      "compute": "blur.comp"
    }
  },
  "work": [
    "w/8",
    "h/8"
  ],
  "push": [
    {
      "type": "i32",
      "value": "1"
    },
    {
      "type": "i32",
      "value": "0"
    },
    {
      "type": "f32",
      "value": "1+rain"
    }
  ]
}
```

```glsl
layout(push_constant) uniform Blur {
    int dx;
    int dy;
    float spread;
};

vec2 sampleOffset(ivec2 size) {
    return vec2(dx, dy) * spread / vec2(size);
}
```

The first entry goes to byte 0, the second to byte 4 and the last to byte 8. There is no import or binding number. Each `value` is a [frame expression](expressions.md) evaluated when the graph records this operation.

## Reuse a program

For a vertical pass, set the first two values to `0` and `1`. A direction switch does not redirect reads or writes. Use separate source and destination images, then feed the horizontal result to the vertical pass. For an integer field use an exactly representable integer expression. To convert a fractional work count, write `ceil(w/8)` explicitly.

Use [frame parameters](uniforms.md) for data many passes share. Use push constants for values that change between uses of the same program. A game scene program uses its own uniform binding mechanism.
