# 11. A street in the rain

A few seconds into a shower, the pavement should look darker than the wall beside it. After the shower the drops should stop quickly, while the stain on the pavement lingers. A single number for “rain” cannot do both jobs.

Continue in your editable pack, or extract [Afterglow 10](../downloads/afterglow-10.zip) and work inside `kavora/`. Keep the `id` and `name` of your own pack. In this project all JSON paths start in `kavora/` and all shader paths start in `kavora/programs/`. Files from lessons 1–10 stay in place unless a step changes them.

## 1. Build a street you can use for the rest of the course

Find a plains biome and an open patch of sky in a creative test world with commands enabled. Lay out a rectangle of stone bricks at least ten blocks wide and twelve long. Replace two rows with polished andesite, then two more with oak planks. Add a bright wall across the far end. A stripe of emerald blocks beside a stripe of gold blocks makes it easy to recognize an upside-down reflection later.

Put a roof four blocks above the left half of the floor. Leave the right half open. Stand near the open end and look along the line between the two halves. Use `/weather clear` and wait for the rain to stop. Save this view. You'll come back to it when the roof starts to matter in lesson 12.

## 2. Give the ground a drying time

Open `frame.json`. Keep the existing `parameters` for now. Add `flash` to `queries` and add the two objects `state` and `shared` alongside it. This excerpt includes the existing `medium` query so you can see where they belong.

```json
{
  "queries": {
    "medium": "camera.medium",
    "flash": "world.lightningFlash"
  },
  "state": {
    "wet": "rain"
  },
  "shared": {
    "halfLife": "rain > prev.wet ? 3 : 24",
    "wet": "rain + (prev.wet - rain) * pow(0.5, gameDelta / halfLife)"
  }
}
```

`state.wet` supplies the initial value. A pack loaded in a storm can start wet. On subsequent updates, `prev.wet` refers to the saved value. The shared expression called `wet` supplies the new value under the same name. Its position after `halfLife` matters because it reads that result.

Imagine an abrupt change from zero rain to full rain. After three seconds the difference from the target has halved. After another three seconds it has halved again. In clear weather the difference halves every 24 seconds instead. Using `gameDelta` in the exponent gives the same decay over a second split into many short frames or a few long frames. The actual game rain level can itself take time to change.

`world.lightningFlash` is a separate short-lived input. Use it for a flash of light. A storm can continue long after the last flash.

## 3. Send the value to two different kinds of program

Replace the two arrays in `frame.json` with these. The first sixteen entries in `parameters` keep their positions. The next eight reserve two groups of four floats. The final slot in `sceneParameters` is now `wet`.

```json
{
  "parameters": [
    "-sin(sunAngle)",
    "cos(sunAngle)",
    "rain",
    "daylight && !medium",
    "mist/100",
    "shafts/100",
    "bloom/100",
    "pow(2,exposure/10)",
    "grade/100",
    "4",
    "0",
    "0",
    "hasOpaque",
    "mobile",
    "published && !fresh && hasPrevious && !mediumChanged && travel<1 && changedSections==0",
    "0",
    "wet",
    "gameDelta",
    "seconds%120",
    "flash",
    "hasRainFace",
    "0",
    "0",
    "0"
  ],
  "sceneParameters": [
    "wallSeconds",
    "rain",
    "daylight?max(.03,cos(sunAngle)*.76+.24):.33",
    "wet"
  ]
}
```

There are two routes through the loader. Minecraft runs `terrain.fsh` during a terrain draw. That program already has `SceneParameters` with a single `vec4 climate`, so it reads the new value as `climate.w`. Later, the graph runs `light.comp` and `aerial.comp`. They use the settings block in the compute prelude. In `common.glsl` replace the entire `Settings` declaration with this one.

```glsl
layout(std140,binding=KV_BIND_CONTROLS) uniform Settings {
    vec2 sunXY;
    float rain, outdoors;
    float mist, shafts, bloom, exposure;
    float grade, lesson, pad0, pad1;
    float solidValid, useMoving, reuse, pad2;
    float wet, stepSeconds, clockSeconds, flash;
    float faceReady, spareA, spareB, spareC;
};
```

`hasRainFace` will only be available once the draw has occurred. That is why it goes into the graph parameters. The shader names `stepSeconds` and `clockSeconds` are ours. Their positions link them to `gameDelta` and `seconds%120`. We'll use both later. Finish the import in step 5 before reloading.

## 4. Record which way the surface faces

Open `scene.json`. Add `rainFace` under `attachments` and append its name to `programs.opaque.targets`. Leave the translucent program as it is. Here is the resulting file.

```json
{
  "surfaces": "surfaces.json",
  "attachments": {
    "surface": {
      "format": "rgba8"
    },
    "rainFace": {
      "format": "rgba8"
    }
  },
  "programs": {
    "opaque": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "targets": [
        "surface",
        "rainFace"
      ]
    },
    "translucent": {
      "vertex": "terrain.vsh",
      "fragment": "terrain.fsh",
      "samplers": {
        "litGround": {
          "binding": 10,
          "after": "light"
        }
      }
    }
  }
}
```

In `terrain.vsh` add the following declaration alongside the outgoing texture coordinates. In `main`, put the assignment immediately after the line that computes `vec3 p`, before multiplying by either matrix.

```glsl
layout(location=4) out vec3 relativePosition;
```

```glsl
relativePosition = p;
```

In `terrain.fsh` find the declaration of `surface` in the opaque branch. Replace the declarations from `#ifdef TRANSPARENT` just above it through the matching `#endif` with the following.

```glsl
#ifdef TRANSPARENT
uniform sampler2D litGround;
#else
layout(location=4) in vec3 relativePosition;
layout(location=2) out vec4 rainFace;
layout(location=1) out vec4 surface;
#endif
```

Location 4 links the two shader stages. Output location 2 selects the second extra color target, after the ordinary game color at 0 and `surface` at 1. The two kinds of location count different things.

Insert this at the very start of `main`, **before** sampling and discarding cutout texels.

```glsl
#ifndef TRANSPARENT
    vec3 area = cross(dFdx(relativePosition), dFdy(relativePosition));
    vec3 n = area * inversesqrt(max(dot(area, area), 1e-24));
    if (dot(n, relativePosition) > 0.0) n = -n;
    rainFace = vec4(n * 0.5 + 0.5, climate.w);
#endif
```

The derivatives give two directions along the triangle. Their cross product is perpendicular to it. We turn the normal towards the camera so the top of a floor points up, then fit its signed components into the zero-to-one range of `rgba8`. The fourth channel stores our dampness. Calculating derivatives early keeps neighboring fragments available for the calculation.

## 5. Read the new target in the graph

Add this entry inside the existing `imports` in `resources.json`. Merge the contents of the object, keeping the other imports. We'll use this convention throughout the second project.

```json
{
  "imports": {
    "faceData": {
      "source": "attachment.rainFace",
      "binding": 38,
      "missing": "zero",
      "valid": "hasRainFace"
    }
  }
}
```

`rainFace` is the name on the scene side. `faceData` is the import name that generates `KV_BIND_FACE_DATA`. `hasRainFace` is the validity expression you used in step 3. If the target is unavailable, the loader can bind a zero texture and the shader can skip the effect.

In `light.comp` add the sampler beside the other texture declarations.

```glsl
layout(binding=KV_BIND_FACE_DATA) uniform sampler2D faceData;
```

Inside the branch that already has a captured terrain surface, insert this just before `float sky=surface.g;`.

```glsl
            if (faceReady > 0.0 && outdoors > 0.0) {
                vec4 face = texelFetch(faceData, p, 0);
                vec3 n = face.xyz * 2.0 - 1.0;
                float film = face.w * smoothstep(0.8, 0.98, n.y);
                c = encode(linearize(c) * mix(vec3(1.0), vec3(0.38, 0.47, 0.56), film));
            }
```

A wall gives a Y component near zero. A floor gives one. Multiplying in linear light prevents our color encoding from changing the strength of the stain. Finally open `aerial.comp` and insert this line immediately before the last `imageStore`.

```glsl
    c += flash * outdoors * (vec3(0.08, 0.10, 0.16) + 0.35 * c);
```

## 6. Watch two different clocks

Reload the pack. Start `/weather rain` and watch a floor tile and the wall behind it. Once the tile darkens, run `/weather clear`. The stain should outlast the falling drops. For a quicker test change the drying half-life to two seconds, reload and repeat. Restore 24 when done.

If the entire wall darkens too, temporarily replace the line containing `c = encode` in your new branch with `c = face.xyz;`. A flat floor should be pale green. A ceiling should have almost no green. Gray everywhere suggests the varying never got a position. A completely missing debug color is a reason to check `targets` and the attachment import first.

The floor under the roof still gets wet. We know which way a surface faces, but nothing in a visible fragment tells us what lies five blocks above it. We'll ask the world for that information next.

Read more about [frame expressions](../reference/uniforms/expressions.md), [weather queries](../reference/uniforms/queries.md) and [scene attachments](../reference/buffers/attachments.md).

[Download Afterglow 11](../downloads/afterglow-11.zip) · [Next → Shelter and materials](12-shelter.md)
