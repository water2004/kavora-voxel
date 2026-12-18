# Trace execution through a graph

Start at `resources.presentation.color`. Find the operation that writes its primary image binding. For each sampler used by that operation find the preceding producer or loader import. Continue backwards until every read has a source. Then check that sequence in execution order.

## Check one conditional branch

Consider a pack that can light a scene using either a depth map or ray queries. Both paths write the same visibility image. A later fog shader samples that image. On a machine without ray queries, the graph still needs a depth map writer. On a machine with queries, a frame with no acceleration structure also needs the fallback.

Check each conditional writer under the same inputs as its readers. The [capability example](../../reference/world/capabilities.md) uses `rays` after a build rather than assuming a supported device guarantees a ready scene.

## Check one compute dispatch

For a working size of 641 × 361 pixels with 8 × 8 groups, dispatch 81 × 46 groups. Use `imageSize` for bounds. When a workgroup cooperatively fills shared memory, have every invocation reach the matching workgroup barrier before inactive lanes return. A workgroup barrier cannot synchronize a neighboring workgroup. Split dependent stages into separate operations.

## Decide what to keep

- An output used later in the frame needs a [sampled view](../../reference/buffers/images.md).
- Reading an earlier neighborhood while overwriting its image requires a second image. Use [a copy](../../reference/programs/control.md) when the destination needs a complete starting snapshot.
- Reading a previously submitted frame requires [history](../../reference/buffers/history.md).
- Reusing a static result can use `once`. Rebuilding a result only when a set of numbers changes can use `changes`.

`checkpoint` concerns submission. It does not identify a producer. The declared array order still matters. See [program order](../../reference/programs/program-order.md) for game boundaries.
