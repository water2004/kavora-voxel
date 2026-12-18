# API 8 reference

Choose the thing you need to change. Each section starts with an overview, then describes the declarations you put in the pack and how to use them in the shader. If you haven't seen a pack before, start with [the four files that make a working program](../architecture/overview.md).

In the [offline reader](../index.html), open an API entry and look for **Try it in a pack**. Each link goes to the step that teaches the technique. For example, [shelter](../tutorial/12-shelter.md) uses the world's precipitation height, while [drawing the rain](../tutorial/17-precipitation.md) reads the visible weather columns. The two inputs solve different problems.

## Pack configuration

[pack.json](pack/pack-json.md) · [Includes and generated macros](pack/preprocessor.md) · [Settings and presets](pack/settings.md) · [Built-in effects](pack/effects.md)

Start here to add a file, expose a slider, select an optional capability or take over a game effect.

## Programs

[Execution order](programs/program-order.md) · [Compute passes](programs/compute.md) · [Graphics passes](programs/graphics.md) · [Scene programs](programs/scene-programs.md) · [Conditions and copies](programs/control.md)

The program type determines who dispatches the work, which vertex inputs exist and how resources are bound.

## Vertex attributes

[Overview](attributes/attributes.md) · [QuadMidUV](attributes/quad-mid-uv.md) · [ObjectRef](attributes/object-ref.md) · [ObjectInfo](attributes/object-info.md) · [ObjectKey](attributes/object-key.md) · [ObjectMaterial](attributes/object-material.md)

Look here for a vertex declaration, the programs where it is valid, the meaning of each component and how it reaches a fragment.

## Buffers and images

[Overview](buffers/buffers.md) · [View color and depth](buffers/view.md) · [Opaque snapshots](buffers/opaque.md) · [Scene attachments](buffers/attachments.md) · [Storage and sampled images](buffers/images.md) · [Textures and SSBOs](buffers/assets.md) · [Image history](buffers/history.md)

Use these pages to decide which version of an image to read and how long it remains valid.

## Uniforms and expressions

[Overview](uniforms/uniforms.md) · [Camera matrices and coordinates](uniforms/camera.md) · [Frame expressions](uniforms/expressions.md) · [Game queries](uniforms/queries.md) · [Push constants](uniforms/push.md)

A shader can only use a game value if it reaches a descriptor, a push constant, a vertex input or a generated constant. The frame expression language runs separately from GLSL.

## World and geometry

[Overview](world/world-data.md) · [Cells and states](world/cells.md) · [Block geometry and regions](world/regions.md) · [Terrain and model geometry](world/meshes.md) · [Dynamic lights](world/lights.md) · [Optional GPU features](world/capabilities.md)

Choose the source by the question you need to answer. A block state, a model and the triangles actually drawn can give different answers.

## Presentation

[Color and foreground](output/presentation.md) · [Motion, depth and reconstruction](output/reconstruction.md)

Define the final image, any separate foreground and the data an external provider can consume.

## Indexes and public headers

The [GLSL library](../../../src/main/resources/voxel/api/) supplies the actual structures and accessors. The following indexes are also available for direct lookup by exact spelling.

[JSON paths](fields.md) · [Game inputs and frame facts](endpoints.md) · [Functions](symbols.md) · [Structures and macros](layouts.md) · [Formats and constants](constants.md)
