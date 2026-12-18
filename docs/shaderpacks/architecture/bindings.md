# From JSON to GLSL

Kavora connects data to your shader in three different ways. To select the right one, start with the program that needs the value.

| Where will the value be read? | How do I supply it? | What do I write in GLSL? |
| --- | --- | --- |
| A compute pass or a graph draw | Declare an import, image, texture or buffer in the resource file. | A descriptor with a numeric `layout(binding=…)`, possibly using a generated macro. |
| A game draw, such as water | Declare a named sampler or an extra attribute on the relevant scene program. | Use the **exact name** from the scene declaration. |
| A scalar expression in JSON | Use a built-in name, option key, game query or derived variable. | To read it in GLSL, place it in a parameter block or in a pass's push constants. |

## A host texture in a graph program

Suppose your fragment data includes a depth value and you want to sample the main view's depth in a compute pass. Add this entry to `resources.json`.

```json
{
  "imports": {
    "surfaceDepth": {
      "source": "view.depth",
      "binding": 2
    }
  }
}
```

For graph programs this generates two equivalent macros. The first follows the local alias, the second follows the standard host endpoint. These are the effective definitions. **Do not paste them into your shader.**

```glsl
#define KV_BIND_SURFACE_DEPTH 2
#define KV_INPUT_VIEW_DEPTH 2
```

Choose one macro and declare the sampler once. The name `zBuffer` below is private to the shader.

```glsl
layout(binding=KV_BIND_SURFACE_DEPTH) uniform sampler2D zBuffer;
float readDepth(ivec2 p) { return texelFetch(zBuffer, p, 0).r; }
```

Renaming the alias to `z` changes the first macro to `KV_BIND_Z`. Changing the binding to 6 changes both numeric values. The alias is useful if you want to switch between `view.depth` and `opaque.depth` without editing GLSL. The fixed macro is useful for a shared header that must always consume one particular input. Dynamic names such as `attachment.mask` rely on the alias.

## An image written by one pass and sampled by another

Pass A needs a writable image. Pass B needs a sampler. Give one allocation both uses and two distinct bindings.

```json
{
  "images": [
    {
      "binding": 4,
      "format": "rgba16f",
      "usage": [
        "storage",
        "sampled"
      ],
      "sampled": 5
    }
  ]
}
```

In pass A, `layout(binding=4,rgba16f) uniform writeonly image2D lit;` lets you call `imageStore(lit,p,value)`. In pass B, `layout(binding=5) uniform sampler2D lighting;` lets you call `textureLod(lighting,uv,0.0)`. Both programs see the same pixels. The graph executes A before B. No file name in that declaration specifies A or B. The program's actual writes establish which pass produces the data.

If you change the resource format, update the explicit GLSL storage qualifier too. For example, `binding 4 expects rgba8, shader declares rgba16f` means both sides found binding 4 but disagree about the representation of one texel. Merely changing `writeonly` cannot fix a format mismatch.

## A number in a graph program

Consider a slider called `strength`. Its name can appear in a frame expression. The shader must still declare where to find the result. These three fragments are sufficient once the manifest names both `options` and `frame`.

**options.json** gives the user a control.

```json
{
  "options": [
    {
      "key": "strength",
      "min": 0,
      "max": 100,
      "step": 5,
      "initial": 65,
      "unit": "PCT"
    }
  ]
}
```

**frame.json** chooses four values in order. `rain` is a built-in scalar. `liquid` is a local name for a game query.

```json
{
  "queries": {
    "liquid": "camera.medium"
  },
  "parameters": [
    "strength/100",
    "rain",
    "liquid",
    "0"
  ]
}
```

**resources.json** exposes the resulting bytes at a binding.

```json
{
  "imports": {
    "controls": {
      "source": "pack.parameters",
      "binding": 6
    }
  }
}
```

**GLSL** reads the block. A `vec4` occupies the first sixteen bytes. Changing the member name does not change the layout.

```glsl
layout(std140, binding=KV_BIND_CONTROLS) uniform Settings { vec4 effect; };
float amount() {
    bool underwater = effect.z == 1.0;
    return underwater ? 0.0 : effect.x * (1.0 - effect.y);
}
```

With default settings in dry air, `effect` is `(0.65,0,0,0)`. In a downpour the first component stays 0.65 but `amount()` becomes zero. The loader writes floats, even for boolean expressions. Read flags as floats and compare to zero. See [uniform blocks](../reference/uniforms/uniforms.md).

## The same number in a game draw

A scene program can run before graph parameters exist. For terrain, actor and hand programs, put the early values in `frame.sceneParameters` instead.

```json
{
  "queries": {
    "liquid": "camera.medium"
  },
  "sceneParameters": [
    "strength/100",
    "rain",
    "liquid",
    "0"
  ]
}
```

In the scene vertex or fragment file, use the block name `SceneParameters` exactly, without a graph binding.

```glsl
layout(std140) uniform SceneParameters { vec4 weather; };
```

`weather.x` is now the strength. Both arrays may coexist. If a graph program also needs this exact early block, import `pack.sceneParameters` there. Keep `pack.parameters` paired with a nonempty `parameters` array.

## A graph image in a game draw

To use pass A's image on a water surface, add a named sampler to `scene.programs.translucent`. The name of the pass that writes 4 is `light` in this example.

```json
{
  "samplers": {
    "riverbed": {
      "binding": 5,
      "after": "light"
    }
  }
}
```

The fragment program declares `uniform sampler2D riverbed;`. The number is the sampled view, `after` names an earlier pass, and the declaration uses the JSON key verbatim. If the water draw comes first there is no current riverbed to read. See [the complete setup](../how-to/riverbed.md).

## A useful rule when debugging

First locate the consumer in the [frame timeline](frame-order.md). If it's a scene draw, check the exact GLSL name and whether the data already exists. If it's a graph pass, check the expanded binding number and descriptor type. If the value came from an expression, check the time of evaluation and then the byte offset. These three checks catch different mistakes.
