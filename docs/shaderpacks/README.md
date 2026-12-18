# Kavora shader pack documentation

A Kavora pack tells Minecraft **when to run your shaders** and **what data they can use**. The pack is a folder or ZIP containing JSON, GLSL and any assets you supply. API 8 targets the Vulkan renderer in Minecraft Java 26.3.

## Start here

- **I write GLSL. How do I plug it in?** Start with [How a pack works](architecture/overview.md), then follow [a frame through the renderer](architecture/frame-order.md). The [binding guide](architecture/bindings.md) connects each JSON declaration to the GLSL that uses it.
- **I'm learning shaders.** [Write your first shader pack](tutorial/01-first-pixels.md) starts with an empty folder. The [course map](tutorial/getting-started.md) lists all 23 lessons and their runnable examples.
- **I have a working pack.** Start with [rain on terrain](tutorial/11-weather.md), [reflections outside the screen](tutorial/15-tracing.md) or [volumetric fog](tutorial/18-volume.md). Each lesson starts from the previous download.
- **I have an Iris pack.** [Port a two-pass effect](porting/iris-example.md) follows one named buffer through both implementations. Keep the two entry points independent.

## Look something up

Browse the [API reference](reference/catalog.md) by topic. If you know the name already, press **/** in the [HTML edition](index.html) and try `QuadMidUV`, `view.depth` or `kvViewRay`.

| Where you are in the renderer | What to read |
| --- | --- |
| Choosing which shaders run | [Pack structure](architecture/structure.md) · [Programs and order](reference/programs/program-order.md) |
| Drawing blocks, entities or hands | [Vertex attributes](reference/attributes/attributes.md) · [Scene programs](reference/programs/scene-programs.md) |
| Moving data between shaders | [Buffers and images](reference/buffers/buffers.md) · [Scene attachments](reference/buffers/attachments.md) |
| Reading the camera, time or player state | [Uniforms](reference/uniforms/uniforms.md) · [Frame expressions](reference/uniforms/expressions.md) |
| Finding surfaces outside the view | [World data](reference/world/world-data.md) · [Terrain and model geometry](reference/world/meshes.md) |
| Producing the final image | [Presentation](reference/output/presentation.md) · [History](reference/buffers/history.md) |

## Build an effect

The [how-to guides](how-to/tasks.md) start from a rendering problem. Try [sampling the riverbed from water](how-to/riverbed.md), [making rain linger](how-to/wetness.md), or [adding a material property](how-to/materials.md).

For an alphabetical search by identifier, see the [field list](reference/fields.md), [inputs and queries](reference/endpoints.md), [GLSL signatures](reference/symbols.md), [memory layouts](reference/layouts.md) and [formats](reference/constants.md).
