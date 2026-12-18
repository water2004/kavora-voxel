# 1. Make a working shader pack

Let's make it obvious that Minecraft is running your code. In a moment the whole world will turn purple. You should still see your hotbar and crosshair. That distinction matters later, when we decide which parts of the picture should pass through fog.

## What you'll need

You'll be writing **GLSL**, the language in which you tell the graphics card how to draw. If you can read a short function, follow an `if` statement and edit a text file, you can start here. We'll introduce the graphics terminology as we use it. You can do the entire course in a text editor with a running copy of Minecraft. You don't need to build the mod.

Use a separate Minecraft Java 26.3 profile with Fabric, Fabric API, Sodium 0.9.2 and Kavora Shaders 0.1.0 installed. In Video Settings, select **Prefer Vulkan**, turn off **Improved Transparency**, then restart the game. Open a world and press **I** to open the shader pack list. If the shortcut is in use, open **Options → Kavora Shaders**. You can reassign the key in Controls.

Open the `shaderpacks` directory belonging to **that profile** in your editor. With a launcher that manages multiple instances, check the instance directory carefully. Creating a pack in a different profile is the easiest way to make a perfectly valid pack invisible.

## 1. Create the pack directory

Open the instance directory in your file manager. This is the directory that contains `mods/` and `saves/`. Look for `shaderpacks/` beside them. If it is missing, create it here. You can open that folder from the pack screen as well.

1. **Inside `shaderpacks/`**, create a folder called `Afterglow`. This is the pack you will select in the game.
2. Open `Afterglow/` and create a folder called `kavora`. Kavora starts looking for the pack here.
3. Open `kavora/` and create a folder called `programs`. Leave it empty for now.
4. Open `Afterglow/` as a folder in your editor. Leave the file tree visible. All paths in the course start here unless a step says otherwise.

## 2. Decide what goes in each file

The game draws a frame. We want to run one program on that frame and return an image for display. Four files will do that job. Here is what the folder will look like by the end of the lesson.

```text
shaderpacks/
└── Afterglow/
    └── kavora/
        ├── pack.json
        ├── resources.json
        ├── passes.json
        └── programs/
            └── start.comp
```

| File | Question it answers |
| --- | --- |
| `kavora/pack.json` | What is this pack called, and where are its other declarations? |
| `kavora/resources.json` | Which image can the program read, and where can it put the result? |
| `kavora/passes.json` | Which program runs, and how many pixels does it process? |
| `kavora/programs/start.comp` | What color should each of those pixels be? |

The first three are JSON. In a JSON object, each quoted name has a value after it. Use commas **between** entries. Leave off the comma after the last entry. A pair of square brackets holds an ordered list. The last file is a compute shader, a GLSL program that runs once for each piece of work you give the GPU.

## 3. Name the pack

Right-click **`kavora/`** in your editor and choose **New File**. Call it `pack.json`. On Windows, enable file name extensions so you can catch an accidental `pack.json.txt`. Paste the following object into the empty file and save it.

```json
{
  "api": 8,
  "id": "afterglow-1",
  "name": "Afterglow 01",
  "resources": "resources.json",
  "graph": "passes.json"
}
```

Minecraft will show **Afterglow 01** in the pack list. The `api` value selects the rules used to read these files. Keep `id` stable as you work. Each downloadable chapter uses its own ID so you can install them side by side. The last two lines tell it where to find the images we'll use and the instructions for drawing them. Those paths start in the folder that contains `pack.json`.

## 4. Reserve an image for the answer

For each frame we want to read the image Minecraft just drew and write a new one. In `kavora/`, next to `pack.json`, create `resources.json`. Save this as its complete contents.

```json
{
  "imports": {
    "base": {
      "source": "view.color",
      "binding": 0
    }
  },
  "images": [
    {
      "binding": 8,
      "format": "rgba8",
      "usage": [
        "storage"
      ],
      "size": [
        "outW",
        "outH"
      ]
    }
  ],
  "presentation": {
    "color": 8
  }
}
```

A **binding** is a number that lets the shader find a resource. We've put the game image at 0 and a blank image at 8. You could use 1 for the second image just as well. Keep the number the same in the shader and in `presentation.color`, which tells Kavora which image to put on screen.

`rgba8` reserves eight bits each for red, green, blue and alpha. We'll write values from 0 to 1. For instance, 1 in the red channel becomes 255 in memory. `storage` lets us choose the exact pixel to write. `outW` and `outH` are the width and height of the display image in pixels.

## 5. Write a shader that paints the screen

Open the empty `kavora/programs/` folder. Create `start.comp` inside it. Paste this whole program, including the first line. Kavora supplies the GLSL version for compute shaders.

```glsl
layout(local_size_x=8, local_size_y=8) in;
layout(binding=8, rgba8) uniform writeonly image2D display;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(display);
    if (any(greaterThanEqual(p, size))) return;
    imageStore(display, p, vec4(0.55, 0.12, 0.82, 1.0));
}
```

The GPU runs many copies of `main` at once. Each copy gets a different pair of integers, `p.x` and `p.y`, which we use as a pixel address. `ivec2` just holds two integers. `vec4` holds four floating-point numbers. Here those numbers specify the purple color and an alpha of 1.

## 6. Schedule the program and run it

Save `start.comp`. Go up one level from `programs/` to `kavora/`. Create `passes.json` beside `resources.json`. We still have to tell the GPU how many copies to run. A **pass** is one operation in the process of drawing a frame. Our first pack has just one. Save this array in `passes.json`.

```json
[
  {
    "name": "start",
    "program": {
      "stages": {
        "compute": "start.comp"
      }
    },
    "work": [
      "outW/8",
      "outH/8"
    ]
  }
]
```

Press **I**, select **Afterglow 01**, and apply the selection. Look for the purple screen. If the world still looks normal, check that the pack is enabled. If the pack is missing entirely, check the folder tree. A shader error with the name `start` means the game found the pack and got as far as compiling the program. Look in `logs/latest.log` for the first error mentioning that pass.

### Why divide by eight?

The first line of the shader groups pixels in squares of 8 by 8. For a window 1,280 pixels wide we need 160 groups across. Make the window just one pixel wider and we need 161. Kavora rounds the work count up, so the last group contains seven extra columns. The `if` in the shader stops those copies before they write beyond the image. Both the group size and the division belong to this particular program.

## 7. Find the corners of the image

Return to `kavora/programs/start.comp`. Replace the `imageStore` line with these two lines, save and press **R**.

```glsl
vec2 uv = (vec2(p) + 0.5) / vec2(size);
imageStore(display, p, vec4(uv, 0.0, 1.0));
```

![Red increases to the right and green increases upwards. The bottom-left corner is almost black.](../images/uv.png)

The two numbers in `uv` describe a location as a fraction of the image width and height. The first pixel covers the interval from 0 to 1 in pixel units, so its center lies at 0.5. That's why we add half a pixel **before** dividing. This convention lets us sample a smaller image at the same place on screen later.

Try swapping `uv` for `uv.yx` in the last line. Predict which corner will turn red before you reload. This little test also tells you which way is up if a later effect appears upside down.

## 8. Sample the picture that Minecraft drew

Stay in `kavora/programs/start.comp`. Add one line immediately above `void main()`.

```glsl
layout(binding=KV_BIND_BASE) uniform sampler2D base;
```

Kavora made the name `KV_BIND_BASE` from the import called `base`. It expands to 0. A `sampler2D` lets us look up a color at a pair of UV coordinates. Replace the line that writes the gradient with these two lines.

```glsl
vec3 rgb = textureLod(base, uv, 0.0).rgb;
imageStore(display, p, vec4(rgb, 1.0));
```

The last argument to `textureLod` selects the original, full-resolution image. Reload. You should see the game again. To prove it's still passing through the shader, put the following line just before `imageStore`.

```glsl
if (uv.x < 0.5) rgb = vec3(dot(rgb, vec3(0.2126, 0.7152, 0.0722)));
```

The left half should lose its color. `dot` multiplies each channel by its weight and adds the three results. Passing that one number to `vec3` makes all three channels equal. This is a quick grayscale preview in display space. We'll start working with light intensities in [the next lesson](02-air.md).

Remove the last experiment before continuing. The finished example simply copies the world. Keep that version handy whenever you want to check what Minecraft actually gave your shader.

## Check your work

Your four files now make a complete pass-through pack. Toggle it with **K**. The image should barely change. If it stays purple, make sure you saved the copy of `start.comp` inside the active pack and pressed **R**. If only part of the image changes, check the two divisions in `work` against both `local_size` values. The [complete ZIP](../downloads/afterglow-1.zip) contains the final pass-through version.

## Pick a view you can return to

A lake with a tree on the opposite bank works well. For the first few lessons, use a creative world with commands enabled. Face the setting sun and try these in chat, one line at a time.

```text
/weather clear
/time set 11935
```

Use the same spot when you compare changes. **R** reloads the active pack. **K** toggles the effect, so you can see whether the far shore changed without moving the camera. Keep the game at native resolution for now. We won't need an upscaler until lesson 9, and even then it's optional.

[Next, use the depth of each pixel to put fog over the lake.](02-air.md)
