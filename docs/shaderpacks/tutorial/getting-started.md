# Afterglow course map

Stand on the shore just before sunset. You can pick out individual leaves on the far bank almost as easily as the pebbles at your feet. What would it take to make that stretch of water feel a hundred blocks wide?

![The lake before any changes](../images/shore-1.png)

![The same view after lesson 4. Haze separates the banks, and the low sun catches the mist.](../images/shore-4.png)

By the end of the first four lessons you'll have made the second picture. You'll use the distance to each visible surface to put haze between you and the far bank. Then you'll follow the gaps between leaves to draw streaks of sunlight. Finally you'll decide how bright the sky can get before it loses its color.

The rest of the course takes you behind that picture. You'll change how Minecraft draws the blocks themselves, cast shadows from outside the camera's view, and find out why a perfectly good still image can fall apart the moment you start walking.

## Follow the lessons

[Begin with an empty folder](01-first-pixels.md). Once you have the first lesson running, keep the same folder open. Each chapter explains the next effect and lists the files you will change.

In the [offline reader](../index.html), select an underlined file name in a step to see the **complete file at the end of that lesson**. Press Escape to return to the same step. To compare two versions, open **Browse files** at the top of the lesson, choose a file and turn on **Changes only**. If you're following along in Markdown, the ZIP for each lesson contains the same files.

## Part I · Light and color

1. [Your first pixels](01-first-pixels.md) — make the game display a color of your choosing, then put the world back.
2. [Distance fog](02-air.md) — find the distance to the rock under the crosshair and use it to soften the far bank.
3. [Sunlight through trees](03-rays.md) — trace a row of samples towards the sun and see what the leaves block.
4. [Bloom and exposure](04-color.md) — let the sky glow without turning clouds into white cutouts.

## Part II · The scene

5. [Terrain and water](05-water.md) — save information while drawing blocks, then let water sample the lit riverbed.
6. [Leaves and torches](06-lights.md) — identify a leaf by its block state and light a dark room with a torch in your hand.
7. [Terrain shadows](07-shadows.md) — draw the world from the sun's point of view and use that second image to test for shade.
8. [Moving shadows](08-models.md) — draw a moving model into the same shadow map.

## Part III · Motion and output

9. [Temporal reconstruction](09-history.md) — find the same surface in the previous frame and recognize when it disappeared.
10. [Hands and packaging](10-hands.md) — keep the spyglass sharp, then take your pack into a clean profile.

## The second project · After the rain

Look down at a polished floor under a striped awning. The exposed stones should darken first. Tilt the camera down until the building opposite slips out of sight. Can you keep its reflection? Now place a block above a puddle. Should the rain stop hitting it immediately? Should the water already on the ground vanish too?

The next thirteen lessons solve these problems in the same pack. If you already know how to write a compute shader, [download lesson 10](../downloads/afterglow-10.zip), extract it and start at lesson 11. The two most useful earlier chapters are [scene attachments](05-water.md) and [history](09-history.md).

![Wet paving under a colored structure in the second project.](../images/foil-world.png)

## Part IV · Rain on terrain

11. [A street in the rain](11-weather.md) — drive a terrain attachment with time, rain and lightning.
12. [Shelter and materials](12-shelter.md) — keep the covered half of the street dry and give stone and wood different finishes.
13. [Moving ripples](13-ripples.md) — build two repeatable maps with different update rates and anchor them to blocks.

## Part V · Reflections and memory

14. [Screen reflections](14-reflections.md) — march a reflected ray against the depth image and measure which hits to trust.
15. [Beyond the screen](15-tracing.md) — use block shapes and a palette buffer to recover reflections beyond the edge of the screen.
16. [Water that stays put](16-reservoir.md) — give each surface a memory, even when you look away or change the roof.

## Part VI · Rendering the storm

17. [Drawing the rain](17-precipitation.md) — generate a stream of instances in compute and draw weather with a graphics pass.
18. [Light in the mist](18-volume.md) — light a camera-aligned volume and integrate it along the view direction.
19. [Optional ray queries](19-queries.md) — trace against terrain triangles on supported devices and keep a working fallback.

## Part VII · Reconstruction and controls

20. [Inspecting history](20-inspector.md) — make a split view and signal where rain invalidates temporal reuse.
21. [Adapting exposure](21-metering.md) — reduce hundreds of luminance samples to one value and adapt over time.
22. [Resource pack materials](22-lab.md) — read LabPBR normals and smoothness without losing the shape of a flat floor.
23. [Quality presets](23-profiles.md) — build a settings menu that changes both the image and the work behind it.

## Compare the same view

These three development captures show how to check a change in a scene you can build in minutes. Lay a strip of stone in the open and place a row of pillars along one side. Give the sun a low angle, hold something in your off hand, and stand still. Keep the time of day fixed while you switch packs.

![Terrain shading in lesson 5. Find the base of the nearest pillar and follow a row of bricks towards the left.](../images/steps-5.png)

![With a shadow map in lesson 7, a strip of shade starts at each pillar. The mortar lines still run across the shaded part.](../images/steps-7.png)

![With reconstruction and the foreground layer in lesson 10, compare the distant bricks with the sharp edges of the spyglass and sleeve.](../images/steps-10.png)

Now walk sideways. The shadows should stay on the same bricks. The spyglass should follow your hand without leaving a trace on the floor. If the shadow moves, check the two uses of the light transform in [lesson 7](07-shadows.md). If a trail follows the spyglass, check where the hand enters the frame in [lesson 10](10-hands.md).

## Download a checkpoint

Each ZIP is a complete pack. To try it in the game, place it directly in `shaderpacks/`. To edit it, extract one copy to a folder and move the ZIP out of `shaderpacks/` so only the editable copy remains. To start halfway through the course, download the lesson **before** the one you want to follow.

| Lesson | What to look for | Installable pack |
| --- | --- | --- |
| [1. First pixels](01-first-pixels.md) | The world returns after the purple test. | [Afterglow 01](../downloads/afterglow-1.zip) |
| [2. Distance fog](02-air.md) | The far shore fades before the near shore. | [Afterglow 02](../downloads/afterglow-2.zip) |
| [3. Sunlight through trees](03-rays.md) | Gaps in the canopy break the sunlight into shafts. | [Afterglow 03](../downloads/afterglow-3.zip) |
| [4. Bloom and exposure](04-color.md) | Bright areas spread light to their neighbors. | [Afterglow 04](../downloads/afterglow-4.zip) |
| [5. Terrain and water](05-water.md) | Water samples the riverbed underneath it. | [Afterglow 05](../downloads/afterglow-5.zip) |
| [6. Leaves and torches](06-lights.md) | A held torch lights a nearby wall. | [Afterglow 06](../downloads/afterglow-6.zip) |
| [7. Terrain shadows](07-shadows.md) | A pillar shades the ground even when you look away from it. | [Afterglow 07](../downloads/afterglow-7.zip) |
| [8. Moving shadows](08-models.md) | A moving model casts a shadow on that same ground. | [Afterglow 08](../downloads/afterglow-8.zip) |
| [9. Temporal reconstruction](09-history.md) | Edges settle when you stop moving. | [Afterglow 09](../downloads/afterglow-9.zip) |
| [10. Hands and packaging](10-hands.md) | A sharp hand moves independently of the reconstructed world. | [Afterglow 10](../downloads/afterglow-10.zip) |
| [11. A street in the rain](11-weather.md) | An upward-facing pavement darkens and slowly dries. | [Afterglow 11](../downloads/afterglow-11.zip) |
| [12. Shelter and materials](12-shelter.md) | Only the exposed floor reflects the sky. | [Afterglow 12](../downloads/afterglow-12.zip) |
| [13. Moving ripples](13-ripples.md) | Rings spread across puddles without following the camera. | [Afterglow 13](../downloads/afterglow-13.zip) |
| [14. Screen reflections](14-reflections.md) | A colored wall appears in the floor while it is in view. | [Afterglow 14](../downloads/afterglow-14.zip) |
| [15. Beyond the screen](15-tracing.md) | The reflection survives when the wall leaves the frame. | [Afterglow 15](../downloads/afterglow-15.zip) |
| [16. Water that stays put](16-reservoir.md) | A newly covered floor dries gradually under its roof. | [Afterglow 16](../downloads/afterglow-16.zip) |
| [17. Drawing the rain](17-precipitation.md) | Rain stops at the roof and passes behind pillars. | [Afterglow 17](../downloads/afterglow-17.zip) |
| [18. Light in the mist](18-volume.md) | The light of a held torch spreads into wet air. | [Afterglow 18](../downloads/afterglow-18.zip) |
| [19. Optional ray queries](19-queries.md) | The same fog pass works with and without hardware ray queries. | [Afterglow 19](../downloads/afterglow-19.zip) |
| [20. Inspecting history](20-inspector.md) | One half of the screen shows a diagnostic mask. | [Afterglow 20](../downloads/afterglow-20.zip) |
| [21. Adapting exposure](21-metering.md) | Exposure eases between a doorway and the open sky. | [Afterglow 21](../downloads/afterglow-21.zip) |
| [22. Resource pack materials](22-lab.md) | A compatible resource pack changes the reflection on wet stone. | [Afterglow 22](../downloads/afterglow-22.zip) |
| [23. Quality presets](23-profiles.md) | Presets change reflections, mist resolution and rain intensity. | [Afterglow 23](../downloads/afterglow-23.zip) |

[Start with the first pixel →](01-first-pixels.md)
