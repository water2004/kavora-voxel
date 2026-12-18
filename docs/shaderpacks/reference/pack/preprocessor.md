# Includes and generated macros

**Valid programs**  Graph compute, vertex and fragment programs support graph definitions. Scene programs use their own game-specific headers and variant defines.

## Version and source order

A graph program starts with your declarations. Kavora writes the GLSL version, enabled extensions, graph definitions and source mapping. A graph compute program then receives `pack.prelude` if you chose one. Graph vertex and fragment programs must include any common declarations themselves. Writing a second `#version` causes compilation to fail.

A scene shader begins with its own version line, for example `#version 460 core`. It can use game includes such as `#include <sodium:chunk_vertex.glsl>`. Don't assume a graph prelude has declared a camera or a workgroup size in a scene shader.

## Include resolution

```glsl
#include "lib/noise.glsl"
#include "api/view.glsl"
```

The first path finds `kavora/programs/lib/noise.glsl` even when the calling file is inside a subdirectory. The second finds the loader's [view header](../../../../src/main/resources/voxel/api/view.glsl). The header needs a camera block declared first. Put each quoted include on its own line. Use lowercase letters, digits and underscores in each segment, then `.glsl`. Paths with `..`, a hyphen or a trailing comment are invalid. Includes are expanded before conditional compilation, so even a disabled branch must refer to an existing file.

## Names the loader generates

| Declaration | Symbol | Meaning in a graph shader |
| --- | --- | --- |
| `"api":8` | `KV_API` | Integer API version. |
| Import alias `litSky` | `KV_BIND_LIT_SKY` | Its binding number. Each capital letter starts a new underscored part. |
| Standard import `view.depth` | `KV_INPUT_VIEW_DEPTH` | Same numeric binding as its local alias. |
| `sections` | `KV_SECTIONS`, `KV_PAGE_COUNT` | Grid dimensions and total section count. |
| `modelTextures:["Sampler0"]` | `KV_TEXTURE_Sampler0` | Channel index passed to the model accessors. The sampler name retains its case. |
| Material default `rough` | `KV_ATTR_ROUGH` | Column used by `worldAttribute`. |
| `presentation.resolve` | `KV_TEMPORAL_HDR`, `KV_RESOLVED_BINDING` | Enables the HDR export interface and identifies the resolved sampler. |

```glsl
#ifdef KV_INPUT_VIEW_DEPTH
layout(binding=KV_INPUT_VIEW_DEPTH) uniform sampler2D zBuffer;
#endif
```

This check tells you whether the pack imported a binding. It cannot tell you whether the current frame produced useful pixels. Use a declared validity flag for an optional capture.

`KV_ID("minecraft:torch")` expands to an unsigned identifier suitable for equality comparisons. Don't use it as an array offset. The [macro index](../layouts.md) lists additional mesh, ray, scene and material variants.
