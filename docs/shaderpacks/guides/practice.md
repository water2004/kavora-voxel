# Troubleshooting a shader pack

## The pack is missing

Open the ZIP and look at the first path. It must contain `kavora/pack.json` directly. A file inside `MyPack/kavora/` is one folder too deep. On Windows turn on file extensions and check for `.json.txt`. Confirm that you are editing the profile that actually launched the game.

## A pass fails to compile

Read the first error that names a program or binding. A later missing pipeline can be the consequence of that error. Look at the [operation](../reference/programs/program-order.md), shader path and [generated declarations](../reference/pack/preprocessor.md) in that order. A storage qualifier such as `rgba16f` must match the format in the image record. A dual-use image has **two** numbers.

With a project checkout, you can also ask the loader to validate a folder or archive without starting Minecraft. From the repository root on Windows run the following command.

```powershell
.\dev.ps1 --offline checkPack '-Ppack=docs/shaderpacks/downloads/amber.zip'
```

This assumes the local build dependencies are installed. Add `'-Ppass=warm'` to focus the check on an operation. The checker verifies linkage and representative shader variants. It cannot prove which draws run in your world, how a driver presents them, or whether a screenshot looks correct.

## The output is black

Start in the shader that writes `presentation.color`. Replace the last store with opaque purple. If it is still black, verify the pass ran, the output binding matches and the work covers the display. Then show the UV gradient from [lesson 1](../tutorial/01-first-pixels.md). Finally sample one input at a time. Treat a missing capture and a real zero differently.

## The artifact only appears in motion

| Symptom | First isolation test |
| --- | --- |
| Sky sways while walking | Use `kvViewRay` for directions and a fixed world point for shadows |
| Image flips with upscaling | Sample `kvResolved` and remove extra Y flips |
| Bright trails follow an edge | Inspect motion sign, jitter removal, history flags and disocclusion separately |
| Terrain becomes pillars after moving | Inspect page tags, ring wrap and invalidations at section boundaries |
| Hand is transparent or sparkles | Check independent depth, matching cutouts and premultiplied coverage |
| Leaf shadows flicker | Inspect atlas alpha at the light-space footprint and projection stability |
| Ores glow with one resource pack | Check specular availability and the LabPBR alpha sentinel |

Record the camera, time, weather, resource pack and scale. Compare at least one still frame and a short moving sequence. Use GPU timings only from a warmed run with the same scene, screen size and reconstruction mode.
