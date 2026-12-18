# Buffers and images

A binding identifies a way to access memory. One image can have a binding for writing, another for filtered reads and a third for last frame's pixels. All programs in a pack share the numbering. Each shader only declares the views it uses.

## Which resource do I need?

| I want to… | Declare in the resource file | Read or write in GLSL |
| --- | --- | --- |
| Read the game as it looks at this point in the frame | [`imports` with `view.color` or `view.depth`](view.md) | `sampler2D` |
| See the terrain behind glass or water | [`opaque.color` and `opaque.depth`](opaque.md) | `sampler2D` |
| Save a normal or material from a game draw | [`attachment.name`](attachments.md) and a scene target | Fragment output, then a sampled import |
| Send a pass result to the next pass | [`images`](images.md) | `imageStore` then `textureLod` |
| Blur pixels without losing their neighbors | Two images or a [copy operation](../programs/control.md) | Read one, write the other |
| Accumulate lighting across frames | [`previous` and `publish`](history.md) | Read a separate history binding |
| Read a noise tile or write a list of lights | [`textures` or `buffers`](assets.md) | A sampler or `std430` block |
| Display the result | [`presentation`](../output/presentation.md) | Write the designated image |

## Binding an import

```json
{
  "imports": {
    "riverbed": {
      "source": "opaque.color",
      "binding": 3
    }
  }
}
```

```glsl
layout(binding=KV_BIND_RIVERBED) uniform sampler2D background;
```

`opaque.color` is a loader name, `riverbed` is a pack alias and `background` is a GLSL variable. Changing the alias changes the generated macro. Renaming the GLSL variable has no effect on the resource. An import alias starts with a lower-case letter and continues with letters or digits. Import each source once.

The examples on these pages are fragments of the object named by `pack.resources`. Merge their arrays and maps into one object. Allocate unique nonnegative binding numbers across imports, images, textures, buffers and their additional views. A pass index, a fragment output location and a binding number have separate meanings.

## Read the correct version

An import usually exposes a resource owned by the game. It follows the game's draw order. A pack image belongs to the graph and has the contents its last writer left there. A scene attachment crosses that boundary. Follow [one frame](../../architecture/frame-order.md) to see when a writer can run before its reader.
