# How a pack works

Suppose you've written a GLSL function that takes a color and warms the highlights. Minecraft already drew the world. How do you get that color into your function, and where does the result go?

Kavora hands your program a texture containing the current view. You tell it to allocate a second image and run your program over the image. Once the program finishes, Kavora presents the result. **JSON describes the work and connects resources. GLSL computes the values.** The same GLSL file can run several times with different inputs, or never run at all if no pass names it.

## A complete pack

These four files form a working API 8 pack. Use a folder named `Amber` in your instance's `shaderpacks` directory. All four paths below are relative to `Amber/`. The example leaves world rendering to the game, so you can test it without writing any terrain shaders.

### kavora/pack.json

```json
{
  "api": 8,
  "id": "amber",
  "name": "Amber",
  "resources": "resources.json",
  "graph": "passes.json"
}
```

This is the entry point. Kavora opens the files named by `resources` and `graph`. Calling a file `passes.json` doesn't make it execute. It is the `graph` property above that makes it part of this pack.

### kavora/resources.json

```json
{
  "imports": {
    "sceneColor": {
      "source": "view.color",
      "binding": 0
    }
  },
  "images": [
    {
      "binding": 1,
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
    "color": 1
  }
}
```

Read this from the outside in. The game owns `view.color`. This pack calls it `sceneColor` and assigns it binding 0. The pack asks for a screen-sized image at binding 1. The `presentation` object tells Kavora to display image 1. It does **not** draw anything into that image.

### kavora/passes.json

```json
[
  {
    "name": "warm",
    "program": {
      "stages": {
        "compute": "amber.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

The render graph is an ordered array. Each entry describes a piece of work. Here the loader dispatches the compute program once, using enough groups of 8 × 8 invocations to cover the output. The name `warm` identifies the operation in diagnostics and in references from other declarations. The shader's entry point is still `main`.

### kavora/programs/amber.comp

```glsl
layout(local_size_x=8, local_size_y=8) in;
layout(binding=KV_BIND_SCENE_COLOR) uniform sampler2D sourceImage;
layout(binding=1, rgba8) uniform writeonly image2D result;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(result);
    if (any(greaterThanEqual(p, size))) return;
    vec2 uv = (vec2(p) + 0.5) / vec2(size);
    vec3 c = textureLod(sourceImage, uv, 0.0).rgb;
    float brightness = dot(c, vec3(0.2126, 0.7152, 0.0722));
    vec3 amber = c * vec3(1.06, 1.0, 0.82);
    imageStore(result, p, vec4(mix(c, amber, smoothstep(0.35, 0.9, brightness)), 1.0));
}
```

Open the shader list with **I**, select **Amber** and apply it. Look at a white cloud and the underside of a tree. The cloud should be warmer and the dark underside should barely change. Replace the color multiplier with `vec3(0.3,1.0,0.3)` and press **R** if you need a more visible test. The example applies a display-space tint to the game image. It doesn't attempt to reconstruct physical light.

### Which names must match?

| In JSON | In the shader | What makes the connection |
| --- | --- | --- |
| `sceneColor` | `KV_BIND_SCENE_COLOR` | Kavora generates a numeric macro from the import alias. Here it expands to 0. |
| `view.color` | `sampler2D sourceImage` | The host defines the resource type. The GLSL variable name is yours. |
| Image `binding: 1` | `layout(binding=1, rgba8)` | Number, format and dimensionality must match. |
| `work: ["outW/8","outH/8"]` | `local_size_x=8, local_size_y=8` | You choose both. The loader rounds group counts up. |
| `presentation.color: 1` | `imageStore(result, …)` | Binding 1 must contain the finished display image. |

Keep the four files open while reading [Bindings and shader interfaces](bindings.md). You'll see why `uniform sampler2D sceneColor` by itself won't import a texture.

## Two places to run shaders

**Scene programs** run on the game's draws. Use them when you need a block's texture coordinates, a vertex's position, material information or control over which fragments survive. A terrain fragment program can write the visible color and an extra attachment containing a material tag. The game chooses the vertices and invokes the program.

**Graph programs** run when the pack schedules them. They can read the tag at a pixel, look up the nearby world, draw a second view for a shadow map, or write the final image. You choose the dispatch or draw size. The loader can pause the graph to let the game draw a translucent layer or the player's hands, then continue with those results available.

A pack can use only graph programs, as Amber does. Add scene programs when you need information the finished picture has already lost. See [the frame timeline](frame-order.md) before sharing images between the two.

## Which file should change?

- To add a **texture**, declare a resource and a matching sampler. See [Images and textures](../reference/buffers/images.md).
- To add a **setting**, define a menu entry, evaluate it in the frame file and place it in a uniform block. See [Settings](../reference/pack/settings.md).
- To add **water shading**, arrange the opaque result before the translucent draw. See [the riverbed example](../how-to/riverbed.md).
- To add **shadows**, decide which geometry to capture and which projection to draw. See [Geometry streams](../reference/world/meshes.md).
- To use **a previous frame**, decide which pass publishes the image and what makes a sample trustworthy. See [History](../reference/buffers/history.md).
