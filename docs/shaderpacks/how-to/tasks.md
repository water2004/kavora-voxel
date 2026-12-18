# How-to guides

These guides start with an effect you want to change. If you do not yet have a pack, follow [the first lesson](../tutorial/01-first-pixels.md) to make one.

## Light and materials

- [Let a water shader see the lit riverbed](riverbed.md). Pause the graph to resume a game draw with a new sampler.
- [Keep surfaces wet after rain](wetness.md). Update a scalar over time and share it between draws.
- [Keep indoor floors dry](exposed-ground.md). Combine a terrain attachment with the precipitation height.
- [Give leaves a custom response to light](materials.md). Distinguish a block rule from a per-face surface tag.
- [Read a LabPBR material](../guides/rendering/advanced.md). Deal with absent companions and the emission sentinel.

## Integration

- [Port an Iris composite and final pass](../porting/iris-example.md). Identify the two versions of one buffer.
- [Reconstruct a stationary pixel](../reference/output/reconstruction.md). Keep motion and display orientation consistent.
- [Debug one stage at a time](../guides/practice.md). Start with a known output and narrow the failure to a single boundary.
