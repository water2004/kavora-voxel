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

[Start with the first pixel →](01-first-pixels.md)
