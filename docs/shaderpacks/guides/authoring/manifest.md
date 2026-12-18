# Check a manifest before shipping

A pack can work from a development folder and fail on another computer. Check three things in a fresh copy of the pack. Does the game find the entry point? Can it load every path? Can a new player reach the intended settings?

## Locate the entry point

Open [Amber](../../downloads/amber.zip). Its first directory is `kavora/`. `pack.json` sits immediately inside it. A second directory called `shaders/` can live alongside it for Iris. Each entry point needs its own files.

Start with [the minimal manifest](../../architecture/overview.md). Keep the pack ID stable between releases. Update the displayed name separately. Use matching case for every file, even on systems where folders are case-insensitive.

## Follow a shader from the entry point

For `"graph":"passes.json"`, open `kavora/passes.json`. Find the operation by name. For `"compute":"warm.comp"`, open `kavora/programs/warm.comp`. Check any prelude and included files. The scene's vertex and fragment sources also start under `programs/`. See [the preprocessor](../../reference/pack/preprocessor.md) for version directives and generated declarations.

A resource in the pack is referenced by a path. A texture in the game uses a namespaced identifier. Test a custom resource pack and the default game textures independently.

## Check the controls

Start from a known profile without saved overrides for this copy. Verify defaults, range increments, labels and preset assignments. Toggle a parent control and verify that dependent items become available. Test a translation other than the one you used during development. See [settings and presets](../../reference/pack/settings.md).

Settings next to an installed pack belong to the user. Do not include those files, shader caches or local logs in a ZIP. A release should open at the same point in the file tree as [the example downloads](../../tutorial/getting-started.md).
