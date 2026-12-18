# 3. Sunlight through trees

Move sideways until the sun peeks through a gap in the leaves. A bright shaft should appear to start in the gap. Walk a little farther and the trunk should break it up. We'll estimate that pattern from the depth image you already have.

![The low sun seen through trees before adding light shafts](../images/forest-1.png)

![The same forest with shafts and the color treatment from lesson 4](../images/forest-4.png)

## Decide what can block the sun

Continue from [lesson 2](../downloads/afterglow-2.zip). Open `Afterglow/kavora/programs/aerial.comp`. For a moment, replace its final store with this line.

```glsl
imageStore(atmosphere, p, vec4(vec3(z == 0.0 ? 1.0 : 0.0), 1.0));
```

Sky should be white. Trunks and individual leaves should be black. Those white gaps are where we're going to find light. Restore the original store.

Consider a point below a gap. Draw an imaginary segment from that point towards the sun on the screen. A segment through the gap meets more white pixels than one behind the trunk. We'll sample along that segment and use the result to brighten the original picture. This technique can only see the surfaces in the current view. A tree behind you can't interrupt a shaft.

## Make a smaller image

Open `kavora/resources.json`. Inside its `images` array, add a comma after the last object, then insert the following new object before the array's closing bracket. The existing atmosphere and display images stay in place.

```json
{
  "binding": 6,
  "format": "rgba16f",
  "usage": [
    "storage",
    "sampled"
  ],
  "sampled": 7,
  "size": [
    "w/4",
    "h/4"
  ]
}
```

We'll do many lookups per pixel, but the resulting light varies slowly. Reducing **each** dimension by four means roughly one sixteenth as many pixels. Use this entry immediately after `aerial` in `passes.json`.

```json
{
  "name": "scatter",
  "program": {
    "stages": {
      "compute": "scatter.comp"
    }
  },
  "work": [
    "w/32",
    "h/32"
  ]
}
```

The divisor is 32 because a group covers eight pixels of the smaller image. Four times eight is 32. In the last entry of `kavora/passes.json` change the name from `air_only` to `finish` and change the compute path to `finish.comp`. This is the complete array after the two edits.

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
    "name": "scatter",
    "program": {
      "stages": {
        "compute": "scatter.comp"
      }
    },
    "work": [
      "w/32",
      "h/32"
    ]
  },
  {
    "name": "finish",
    "program": {
      "stages": {
        "compute": "finish.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

## Give the shaft its own slider

Replace `kavora/options.json` with this file. The second item creates a control that can be set to zero for a direct comparison.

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
    },
    {
      "key": "shafts",
      "unit": "PCT",
      "min": 0,
      "max": 150,
      "step": 5,
      "initial": 90
    }
  ]
}
```

Now replace `kavora/frame.json`. The sixth value supplies `shafts` in the settings block of `common.glsl`. The tenth value selects the new effect. Notice how `lesson` becomes 3 on the GPU even though we have never declared a control with that name.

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
    "shafts/100",
    "0",
    "0",
    "0",
    "3",
    "0",
    "0"
  ]
}
```

In `kavora/lang/en_us.json` keep the existing label and add the new name. The downloaded file already has labels for the following lesson as well.

```json
{
  "kv.option.lesson": "Lesson",
  "ag.original": "Original",
  "ag.air": "Atmosphere",
  "ag.rays": "Light shafts",
  "ag.final": "Finished",
  "kv.option.mist": "Mist",
  "kv.option.shafts": "Light shafts",
  "kv.option.bloom": "Bloom",
  "kv.option.exposure": "Exposure",
  "kv.option.grade": "Color grade"
}
```

## Project a direction

Create `kavora/programs/scatter.comp` alongside `aerial.comp`. Start with this code. The input is `air` at binding 5 and the output is `scatter` at 6. For this first experiment we only need the output and the depth texture supplied by the prelude.

```glsl
layout(binding=5) uniform sampler2D air;
layout(binding=6, rgba16f) uniform writeonly image2D scatter;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(scatter);
    if (any(greaterThanEqual(p, size))) return;
    vec2 uv = (vec2(p) + 0.5) / vec2(size);
    // Insert the projection and loop here.
}
```

At the comment inside `main` insert the projected sun direction.

```glsl
vec4 sun = vp * vec4(sunXY, 0.0, 0.0);
```

You can think of `vp` as the camera transformation that takes a world point towards a screen coordinate. For a point we'd use a final component of 1. Here we use 0 because a direction shouldn't slide across the sky when we walk. Check `sun.w` before dividing. When the sun is behind the camera, projecting it through the back of the screen can put a second shaft on the opposite horizon.

Immediately after the line that computes `sun`, add this loop and store. Keep both inside the braces of `main`.

```glsl
float beam = 0.0;
if (sun.w > 0.01 && outdoors > 0.0) {
    vec2 center = sun.xy / sun.w * 0.5 + 0.5;
    for (int i = 0; i < 32; ++i) {
        float t = (float(i) + 0.5) / 32.0;
        vec2 s = mix(uv, center, t * 0.95);
        float visible = textureLod(depthTex, s, 0.0).r == 0.0 ? 1.0 : 0.0;
        beam += visible * (1.0 - t) / 16.0;
    }
}
imageStore(scatter, p, vec4(0.0, 0.0, 0.0, beam));
```

Why divide by 16? The weights fall from almost 1 to almost 0, so their average is 0.5. With 32 samples an entirely open segment contributes 16 before normalization. Increasing the sample count without changing the divisor would make the scene brighter.

## Display the result

Create `kavora/programs/finish.comp` next to `scatter.comp`. The first three declarations connect the completed air and scatter images to the display. The function also contains the next lesson's color treatment. At `lesson = 3` the call to `film` stays disabled.

```glsl
layout(binding=5) uniform sampler2D air;
layout(binding=7) uniform sampler2D light;
layout(binding=8,rgba8) uniform writeonly image2D display;
vec3 glowAt(vec2 uv) {
    vec2 texel=1./vec2(textureSize(light,0));
    vec3 sum=vec3(0.);
    float total=0.;
    for (int y=-3;y<=3;y++) for (int x=-3;x<=3;x++) {
        vec2 o=vec2(x,y);
        float weight=exp(-.31*dot(o,o));
        sum+=textureLod(light,uv+o*texel,0.).rgb*weight;
        total+=weight;
    }
    return sum/total;
}
vec3 film(vec3 c) {
    vec3 x=c*exposure*.84;
    vec3 mapped=clamp((x*(2.51*x+.03))/(x*(2.43*x+.59)+.14),0.,1.);
    float y=luma(mapped);
    vec3 split=mix(vec3(.83,.98,1.08),vec3(1.12,.99,.84),smoothstep(.04,.76,y));
    // Desaturate intense single-channel primaries before warming the highlights.
    vec3 balanced=mix(vec3(y),mapped,.81)*split;
    return mix(c,balanced,grade);
}
void main() {
    ivec2 p=ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p,displaySize))) return;
    vec2 uv=(vec2(p)+.5)/vec2(displaySize);
    vec3 c=textureLod(air,uv,0.).rgb;
    if (lesson>=3.) {
        float beam=textureLod(light,uv,0.).a;
        float z=textureLod(depthTex,uv,0.).r;
        float distanceFade=z==0. ? .22 : smoothstep(1.,18.,length(kvViewPosition(uv,z)));
        c+=mix(vec3(.96,.9,.78),vec3(1.,.49,.18),evening())*beam*shafts*.32*distanceFade;
    }
    if (lesson>=4.) c=film(c+glowAt(uv)*bloom*.46);
    vec3 result=lesson==1. ? textureLod(original,uv,0.).rgb : encode(c);
    imageStore(display,p,vec4(result,1.));
}
```

Save the files and reload. You can retire `air_only.comp` once you see the combined picture. The fourth component in the sample from `light` holds the integral you just calculated.

## Look at the shaft by itself

To inspect the result, temporarily replace the final store in `finish.comp`. We're using the fourth channel of an intermediate image as a number, so it has no effect on transparency.

```glsl
imageStore(display, p, vec4(vec3(textureLod(light, uv, 0.0).a), 1.0));
```

![The shaft mask in isolation. Bright streaks follow openings in the canopy.](../images/shafts.png)

Restore the final store. In `finish.comp` follow `beam` to the addition just before the color grade. The warm color is strongest at sunset. `distanceFade` weakens the effect on surfaces very close to you, where there's little air in front of the surface.

## Turn away from the sun

Try it before copying the completed `scatter.comp`. At the screen edge, texture sampling can keep returning the last column. A bright strip of sky then produces an implausibly long streak. The finished version reduces the strength near the edge and gives more weight to directions close to the sun. It also fades the effect as rain builds up.

Replace the experimental `kavora/programs/scatter.comp` with the complete version below. Follow the extra `edge` and `falloff` terms to see which of them suppresses the shaft as the sun moves off screen. The first loop fills RGB with bright colors for the next lesson.

```glsl
layout(binding=5) uniform sampler2D air;
layout(binding=6,rgba16f) uniform writeonly image2D scatter;
void main() {
    ivec2 p=ivec2(gl_GlobalInvocationID.xy), size=imageSize(scatter);
    if (any(greaterThanEqual(p,size))) return;
    vec2 uv=(vec2(p)+.5)/vec2(size);
    // RGB stores bright energy. Alpha holds visibility along the screen-space sun ray.
    vec3 glow=vec3(0.);
    for (int i=0;i<4;i++) {
        vec2 o=vec2(i&1,i>>1)-.5;
        vec3 c=textureLod(air,uv+o*.5/vec2(size),0.).rgb;
        glow+=c*smoothstep(.34,1.4,luma(c))*.25;
    }

    float beam=0.;
    vec4 sun=vp*vec4(sunXY,0.,0.);
    if (sun.w>.01 && outdoors>0.) {
        vec2 center=sun.xy/sun.w*.5+.5;
        float edge=1.-smoothstep(.45,.62,max(abs(center.x-.5),abs(center.y-.5)));
        float falloff=pow(max(0.,dot(kvViewRay(uv),vec3(sunXY,0.))),6.);
        if (edge*falloff>0.) {
            for (int i=0;i<32;i++) {
                float t=(float(i)+.5)/32.;
                vec2 s=mix(uv,center,t*.95);
                float visible=textureLod(depthTex,s,0.).r==0. ? 1. : 0.;
                beam+=visible*(1.-t)/16.;
            }
            beam*=falloff*edge*(1.-rain)*smoothstep(-.07,.04,sunXY.y);
        }
    }
    imageStore(scatter,p,vec4(glow,beam));
}
```

Save and reload. Walk past a trunk and watch the streak move. Then face away from the sun. If you still see a shaft, check the `sun.w` test and make sure you write zero even on the frames where you skip the loop.

[Next, give the sky room to glow →](04-color.md)

[Download the completed lesson](../downloads/afterglow-3.zip).
