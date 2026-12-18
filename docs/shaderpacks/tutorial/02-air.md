# 2. Distance fog

Look at the two banks. We want the rock by your feet to keep its dark cracks while the trees on the other side of the lake fade into the evening light. A blue tint over the whole screen would change both equally. Let's find out how far the light from each pixel has travelled.

![With fog, the far shore takes on the color of the sky. The foreground still has contrast.](../images/shore-2.png)

Start in the folder you built in [lesson 1](01-first-pixels.md). Keep `Afterglow/kavora/programs/start.comp` open. In another tab open `Afterglow/kavora/resources.json`. We will work in two stages. First we will add fog to the one program we already have. Once it works we will split it into two programs so we can reuse its result.

## 1. Bind the depth texture and camera

Replace the contents of `kavora/resources.json` with this complete file. Compare the `imports` to your previous version. The existing color stays at 0. We have added a depth texture at 1 and the camera at 2. Leave the display image at 8.

```json
{
  "imports": {
    "base": {
      "source": "view.color",
      "binding": 0
    },
    "depth": {
      "source": "view.depth",
      "binding": 1
    },
    "camera": {
      "source": "frame.camera",
      "binding": 2
    }
  },
  "images": [
    {
      "binding": 8,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    }
  ],
  "presentation": {
    "color": 8
  }
}
```

Return to `kavora/programs/start.comp`. Add the following above `main`. The camera is a **uniform block**, a group of values that every pixel in this pass can read. The first include supplies its members in the order Kavora writes them. The second supplies functions that use those members, so it belongs outside the braces.

```glsl
layout(binding=KV_BIND_DEPTH) uniform sampler2D depthTex;
layout(std140, binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
```

Inside `main`, keep everything through the line that calculates `uv`. Replace everything **after that line and before the closing brace** with the following. This also works if you started from the ZIP, which combines the color lookup and store on one line.

```glsl
float z = textureLod(depthTex, uv, 0.0).r;
imageStore(display, p, vec4(vec3(z), 1.0));
```

Reload. Much of the scene will be almost black. Walk towards a wall and it brightens. The depth buffer stores a value used to decide which surface wins at a pixel. Here **nearer means larger**, and zero normally means no surface wrote depth there. A value of 0.1 doesn't mean ten blocks, or even ten percent of the render distance. Doubling the distance to the wall will roughly halve its value under a typical perspective projection.

## 2. Measure in blocks

Replace the last `imageStore` with this. Keep the line that reads `z`.

```glsl
float preview = 1.0;
if (z > 0.0) {
    vec3 position = kvViewPosition(uv, z);
    vec3 fromEye = position - kvOpticalOffset();
    preview = clamp(length(fromEye) / 100.0, 0.0, 1.0);
}
imageStore(display, p, vec4(vec3(preview), 1.0));
```

![Distance divided by 100. The sky and anything beyond 100 blocks are white.](../images/distance.png)

Think of a pixel as a line of sight. `uv` tells us which line, and `z` tells us where along it the game drew the visible surface. `kvViewPosition` undoes the camera projection to recover a point measured in blocks. Minecraft can move the optical center slightly when you walk. Subtracting `kvOpticalOffset()` measures from that center. `length` gives us one number we can use for the fog.

Look straight at a wide wall. Its edges should be a little brighter than its center because they're farther from your eye. That would be easy to miss if you only used the forward coordinate.

## 3. Give the air a color

Keep `z` and replace everything below it inside `main`. First convert the display color to an approximation of linear light. In this space averaging two values is a reasonable way to mix their light intensities. We'll undo the conversion when we write the result.

```glsl
vec3 c = pow(textureLod(base, uv, 0.0).rgb, vec3(2.2));
if (z > 0.0) {
    float d = length(kvViewPosition(uv, z) - kvOpticalOffset());
    float amount = 1.0 - exp(-0.003 * max(d - 5.0, 0.0));
    c = mix(c, vec3(0.42, 0.57, 0.76), amount);
}
imageStore(display, p, vec4(pow(c, vec3(1.0 / 2.2)), 1.0));
```

`mix` returns the first color when the last argument is zero. At one it returns the second color. The five-block allowance keeps the tools in your hand clear. Beyond that, imagine each additional block of air letting the same *fraction* of the remaining light through. Multiplying that fraction many times gives an exponential. At 105 blocks we keep about 74% of the original light. At 205 we keep about 55%.

Try `0.012` instead of `0.003`. You can see the mountain disappear while the same nearby stone stays sharp. Leave the sky alone for this experiment. Treating zero depth like a nearby wall would give the horizon a hard seam.

## 4. Let the player change the density

Go up from `programs/` to `kavora/`. Create `options.json` beside `pack.json`. Enter this complete file to add a slider that moves in steps of five percentage points.

```json
{
  "options": [
    {
      "key": "mist",
      "unit": "PCT",
      "min": 0,
      "max": 150,
      "step": 5,
      "initial": 75
    }
  ]
}
```

The menu supplies an integer. The shader wants a fraction and a way to tell whether the camera is underwater. In the same `kavora/` folder, create `frame.json`. Enter these expressions in order. The first turns 75 into 0.75.

```json
{
  "queries": {
    "medium": "camera.medium"
  },
  "parameters": [
    "mist/100",
    "rain",
    "daylight && !medium",
    "0"
  ]
}
```

## 5. Wire the menu to the shader

Open `kavora/pack.json`. It must point to both files you just created. Your manifest should now look like this.

```json
{
  "api": 8,
  "id": "afterglow-1",
  "name": "Afterglow 01",
  "resources": "resources.json",
  "graph": "passes.json",
  "frame": "frame.json",
  "options": "options.json"
}
```

In `kavora/resources.json` add the `controls` import. This is the complete file at this point. There is still just one output image.

```json
{
  "imports": {
    "base": {
      "source": "view.color",
      "binding": 0
    },
    "depth": {
      "source": "view.depth",
      "binding": 1
    },
    "camera": {
      "source": "frame.camera",
      "binding": 2
    },
    "controls": {
      "source": "pack.parameters",
      "binding": 3
    }
  },
  "images": [
    {
      "binding": 8,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    }
  ],
  "presentation": {
    "color": 8
  }
}
```

In `kavora/` create a new folder named `lang`. Create `en_us.json` inside `lang/` and give the slider a readable name.

```json
{
  "kv.option.mist": "Mist"
}
```

The lesson ZIP also contains an optional translation in `kavora/lang/zh_cn.json`. The English file covers the labels used in this course. You can copy the additional language file unchanged or supply your own translation.

Return to `kavora/programs/start.comp`. Above `main`, declare the same four numbers in the same order. The zero pads the block to a complete group of four.

```glsl
layout(std140, binding=KV_BIND_CONTROLS) uniform Settings {
    float mist, rain, outdoors, padding;
};
```

Replace the line that defines `amount` with these two.

```glsl
float thickness = 0.004 * mist * (1.0 + rain) * max(d - 5.0, 0.0);
float amount = outdoors * (1.0 - exp(-thickness));
```

At the default 75%, `0.004 × 0.75` recovers the value we tried by hand. `daylight` describes the kind of sky the dimension has. It stays true at night. Checking `medium` separately keeps our outdoor haze out of the water.

Save and reload now. Open the active pack's settings. Change **Mist** from 75 to 0 and back. If the slider moves but the fog never changes, compare the order of the four values in the frame file with the order of the four floats in `Settings`.

## 6. Give the next effect a complete picture to sample

The next lesson needs to look up the fogged image at many positions. A compute shader cannot assume a neighboring invocation has already finished writing its pixel. We will finish the whole image in one pass, then sample it in a second.

In `kavora/resources.json`, keep every import and the existing display image. Add one new image. Save this as the complete `kavora/resources.json` file for the two-pass version. Look at the entry with primary binding 4. We will write floating-point color there. Binding 5 will sample the same pixels. The extra precision preserves highlights that would otherwise be clamped to 1.

```json
{
  "imports": {
    "base": {
      "source": "view.color",
      "binding": 0
    },
    "depth": {
      "source": "view.depth",
      "binding": 1
    },
    "camera": {
      "source": "frame.camera",
      "binding": 2
    },
    "controls": {
      "source": "pack.parameters",
      "binding": 3
    }
  },
  "images": [
    {
      "binding": 4,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 5
    },
    {
      "binding": 8,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    }
  ],
  "presentation": {
    "color": 8
  }
}
```

Open `kavora/programs/` and create **three** files in this order.

### Create kavora/programs/common.glsl

Move the camera, both samplers and the settings block into one file. It also needs to declare the workgroup size. The loader will put these declarations at the start of both programs. That is why you only see one copy of `layout(local_size_x=8,local_size_y=8)`.

```glsl
layout(local_size_x=8,local_size_y=8) in;
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
layout(std140,binding=KV_BIND_CONTROLS) uniform Settings {
    vec2 sunXY;
    float rain, outdoors;
    float mist, shafts, bloom, exposure;
    float grade, lesson, pad0, pad1;
};
layout(binding=KV_BIND_BASE) uniform sampler2D original;
layout(binding=KV_BIND_DEPTH) uniform sampler2D depthTex;

float luma(vec3 c) { return dot(c,vec3(.2126,.7152,.0722)); }
float evening() {
    return outdoors*(1.-rain)*(1.-smoothstep(.04,.48,abs(sunXY.y)));
}
vec3 linearize(vec3 c) { return pow(max(c,vec3(0.)),vec3(2.2)); }
vec3 encode(vec3 c) { return pow(max(c,vec3(0.)),vec3(1./2.2)); }
```

The variable `original` is what we used to call `base`. Both declarations use `KV_BIND_BASE`. Only the variable name has changed. The larger settings block has room for the sun's direction and the next two effects.

### Create kavora/programs/aerial.comp

Start with the haze calculation from `start.comp`. Instead of immediately converting it back to display color, the new program writes light into the floating-point image. A second branch handles pixels with no depth. Save this as `aerial.comp`.

```glsl
layout(binding=4,rgba16f) uniform writeonly image2D atmosphere;
void main() {
    ivec2 p=ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p,viewSize))) return;
    vec2 uv=(vec2(p)+.5)/vec2(viewSize);
    float z=texelFetch(depthTex,p,0).r;
    vec3 c=linearize(texelFetch(original,p,0).rgb);
    vec3 ray=kvViewRay(uv);
    float sunset=evening();
    // Compress blue chroma smoothly before applying the warm horizon tint.
    c=mix(c,vec3(luma(c))*.87,outdoors*.34*smoothstep(.0,.12,c.b-max(c.r,c.g)));
    float facing=max(dot(ray,vec3(sunXY,0.)),0.);
    float daylight=smoothstep(-.18,.35,sunXY.y);
    float rim=exp(-4.*abs(ray.y));
    vec3 amber=vec3(1.,.43,.14);

    if (z==0.) {
        // Preserve clouds and the original sun. Lift highlights above 1 before bloom.
        float bright=smoothstep(.68,1.,luma(c));
        c*=mix(vec3(1.),vec3(1.25,.68,.42),sunset*sqrt(rim));
        c+=sunset*amber*(.23*rim*pow(facing,5.)+1.7*bright*pow(facing,48.));
    } else {
        float d=length(kvViewPosition(uv,z)-kvOpticalOffset());
        float thickness=.004*mist*(1.+rain)*max(d-5.,0.);
        float amount=outdoors*(1.-exp(-thickness))*(.48+.52*rim);
        vec3 fog=mix(vec3(.012,.021,.05),vec3(.42,.57,.76),daylight);
        fog=mix(fog,vec3(.66,.31,.18),sunset*.72);
        fog+=sunset*amber*pow(facing,7.)*.48;
        c=mix(c,fog,amount);
    }
    imageStore(atmosphere,p,vec4(c,1.));
}
```

Find the calculation of `d` inside the non-sky branch. This is the distance you just measured. The new sky branch warms pixels near the sun. Setting `rim` to zero briefly shows how the horizon color changes.

### Create kavora/programs/air_only.comp

The last program reads through binding 5 and writes the display image at 8. The line containing `encode` performs the final conversion that we removed from the first pass. Save this as `air_only.comp`.

```glsl
layout(binding=5) uniform sampler2D air;
layout(binding=8,rgba8) uniform writeonly image2D display;
void main() {
    ivec2 p=ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p,displaySize))) return;
    vec2 uv=(vec2(p)+.5)/vec2(displaySize);
    imageStore(display,p,vec4(encode(textureLod(air,uv,0.).rgb),1.));
}
```

## 7. Run both passes in order

Open `kavora/frame.json` and replace the file with these expressions.

```json
{
  "queries": {
    "medium": "camera.medium"
  },
  "parameters": [
    "-sin(sunAngle)",
    "cos(sunAngle)",
    "rain",
    "daylight && !medium",
    "mist/100",
    "0",
    "0",
    "0",
    "0",
    "2",
    "0",
    "0"
  ]
}
```

The first two components are the solar direction. `mist` now occupies the fifth slot. Compare it with the declaration in `common.glsl`. Replace `kavora/passes.json` with this array.

```json
[
  {
    "name": "aerial",
    "program": {
      "stages": {
        "compute": "aerial.comp"
      }
    },
    "work": [
      "w/8",
      "h/8"
    ]
  },
  {
    "name": "air_only",
    "program": {
      "stages": {
        "compute": "air_only.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

In `kavora/pack.json` add the prelude so Kavora inserts `common.glsl` before both compute programs. Keep your working pack's original ID and display name. The complete manifest now reads as follows.

```json
{
  "api": 8,
  "id": "afterglow-1",
  "name": "Afterglow 01",
  "resources": "resources.json",
  "graph": "passes.json",
  "frame": "frame.json",
  "options": "options.json",
  "prelude": "common.glsl"
}
```

The first program covers the render size. The second covers the display size. At native resolution they are the same. At half resolution only the second pass needs to cover every display pixel. Save, reload, and move the old `start.comp` out of `programs/` once the result looks right.

Set **Mist** to zero. The distance effect should disappear. The sky can still turn amber because `aerial.comp` gives it a separate color treatment. Now find a tree between you and the sun for [lesson 3](03-rays.md).

[Download the complete second lesson](../downloads/afterglow-2.zip).
