# Kavora documentation

Open the [offline documentation site](shaderpacks/index.html) in a browser, or browse the [shader pack documentation](shaderpacks/README.md) here.

| Section | Purpose |
| --- | --- |
| [Architecture](shaderpacks/architecture/overview.md) | What the loader owns, how JSON selects programs and what a frame looks like |
| [API reference](shaderpacks/reference/catalog.md) | Programs, attributes, uniforms, images, buffers, world data and output contracts |
| [How-to guides](shaderpacks/how-to/tasks.md) | Working examples that use multiple parts of the API |
| [Porting from Iris](shaderpacks/porting/iris-example.md) | The same effect in two independent layouts |
| [Your first shader pack](shaderpacks/tutorial/01-first-pixels.md) | Start with an empty directory and put your first pixel on screen |
| [Afterglow course](shaderpacks/tutorial/getting-started.md) | 23 lessons with runnable packs, from a color filter to reflections and volumetric rain |

The [field lists](shaderpacks/reference/fields.md) are compact lookup tables. The [agent workflow](../.agents/skills/kavora-iris-port/SKILL.md) lives outside the author documentation.

## Installable examples

[Amber](shaderpacks/downloads/amber.zip) · [Layer Study](shaderpacks/downloads/layers.zip) · [Rain Study](shaderpacks/downloads/rain-study.zip) · [Afterglow 10](shaderpacks/downloads/afterglow-10.zip) · [Afterglow 23](shaderpacks/downloads/afterglow-23.zip)

Put one ZIP in the active instance's `shaderpacks/` folder. The HTML manual includes a source browser. To edit an example, unpack its ZIP and open the JSON and GLSL files in a text editor.

Use `checkPack` and in-game tests to verify shader behavior.
