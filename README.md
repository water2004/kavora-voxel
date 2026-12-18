# Kavora Shaders · 0.1.0

Kavora Shaders loads Vulkan shader packs on Minecraft Java 26.3 with Fabric and Sodium. The loader handles game capture, GPU resources, presentation and optional reconstruction. A pack supplies the shading programs, render passes and quality controls. The loader can run with no pack selected.

## Install

1. Use Java 25, Fabric Loader 0.20.1, Fabric API 0.165.0+26.3 and Sodium 0.9.2 for 26.3. Install `kavora-shaders-0.1.0.jar` in the client profile's `mods/` folder. Use one renderer per profile. The standalone Kavora Voxel mod on `main` owns the same game hooks.
2. Select **Prefer Vulkan** in Video Settings, turn off **Improved Transparency** and restart the client.
3. Place an API 8 pack in `shaderpacks/`. Choose a folder or an archive with `kavora/pack.json` at its root. This branch includes [Afterglow](docs/shaderpacks/downloads/afterglow-23.zip) and builds a separate Kavora Voxel reference pack.
4. Press **I** to choose the pack or open **Options → Kavora Shaders**. **K** toggles shaders and **R** reloads the active pack. The first world entry displays shader preparation progress.

Video settings and the current selection live in `config/kavora-shaders.json`. Pack settings are stored beside each pack. See [settings and presets](docs/shaderpacks/reference/pack/settings.md). Item light overrides use `assets/kavora-shaders/held_lights.json`.

## Write a shader pack

Open the [API 8 manual](docs/shaderpacks/README.md) or open [index.html](docs/shaderpacks/index.html) locally for offline search and source examples.

- [Make your first pack](docs/shaderpacks/tutorial/01-first-pixels.md) and [follow the 23 lessons](docs/shaderpacks/tutorial/getting-started.md).
- [Trace a binding from JSON to GLSL](docs/shaderpacks/architecture/bindings.md) or [look up an API](docs/shaderpacks/reference/catalog.md).
- [Port an Iris effect](docs/shaderpacks/porting/iris-example.md). The [migration skill](.agents/skills/kavora-iris-port/SKILL.md) is for coding agents.

## Optional reconstruction and frame generation

The same [Kavora providers](native/probe.hpp) work with either renderer. Install any of `kavora-dlss`, `kavora-fsr` or `kavora-xess` as a separate Fabric JAR. They contain no mod entrypoints and have no effect without a renderer. The host discovers the available Vulkan features and pack outputs. The current XeSS provider implements reconstruction only. The SDK binaries currently target Windows x86-64.

## Build

Run from a checkout with Java 25. The PowerShell wrapper uses project-local Gradle and temporary directories.

```powershell
.\dev.ps1 build
.\dev.ps1 checkPack '-Ppack=docs/shaderpacks/downloads/afterglow-23.zip'
.\dev.ps1 runScenes -PbuiltPack '-Pscenes=smoke'
```

The mod goes to `build/libs/`. The companion pack goes to `build/shaderpacks/`. Neither the mod nor the example pack requires a vendor SDK. To build providers separately, supply the SDK trees matching [the lock](native/sdk.lock.json) under `.dev/sdk/`, then run `python tools/addons.py` with MSVC and CMake. Provider JARs go to `build/addons/`. Review vendor redistribution terms before sharing binaries.
