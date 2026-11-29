# IrisOptimize(あいりすおぷてぃまいず！)

An OpenGL 4.6 compute-driven terrain renderer for Minecraft 1.21.1 (Fabric / NeoForge). Work in progress.

I named it "Optimized," but it has effectively turned into a redesign.
## Overview

Replaces multi-pass terrain rasterization with a visibility buffer pipeline and GPU-driven culling, falling back to Sodium when OpenGL 4.6 is unavailable.

- **Rendering:** 32-bit V-Buffer geometry pass + compute resolve (`GLSL 460`)
- **Culling:** 2-pass frustum and occlusion culling using Reversed-Z depth and SPD Hi-Z pyramids, followed by GPU primitive compaction and `glMultiDrawElementsIndirect`
- **Memory & State:** OpenGL 4.6 Direct State Access (DSA), persistent-mapped explicit-flush ring buffers, camera-relative coordinates, and a DAG-based render graph with transient resource aliasing
- **Resources:** Resolution-bucketed `GL_TEXTURE_2D_ARRAY` with compute BC compression, section-indexed sparse light pool, and 2D biome color maps

## Requirements

- Minecraft 1.21.1 (Fabric or NeoForge)
- Java 21+
- OpenGL 4.6 Core Profile capable GPU and driver

## Repository Layout

`:core-gl` and `:pipeline` have no Minecraft or Sodium dependencies.

| Module | Description |
| :--- | :--- |
| `:core-gl` | GL 4.6 DSA wrappers, ring buffers, range allocators, `std140`/`std430` layouts, shader compiler |
| `:pipeline` | Render graph DAG, transient resource pool, V-Buffer / Hi-Z / resolve pipeline |
| `:shader-spec` | GLSL 460 compute/graphics shaders and `mvp_pipeline.json` |
| `:mc-bridge:common` | Sodium integration, greedy meshing capture, Mixins |
| `:mc-bridge:fabric` | Fabric client entrypoint and Loom configuration |
| `:mc-bridge:neoforge` | NeoForge client entrypoint and ModDevGradle configuration |
| `:tools` | GLSL preprocessor and static shader linter |

## Building & Running

### Tests and Validation

```powershell
# Windows
.\gradlew.bat check validateShaders lintShaders checkModuleBoundaries
```

```bash
# Linux / macOS
./gradlew check validateShaders lintShaders checkModuleBoundaries
```

### Client

```powershell
.\gradlew.bat :mc-bridge:fabric:runClient
.\gradlew.bat :mc-bridge:neoforge:runClient
```

### Profiling & Debug Flags

Pass via `-D` to `runClient` (quote each `-D` argument in PowerShell):

```powershell
.\gradlew.bat :mc-bridge:fabric:runClient "-Dirisoptimize.profileLog=true" "-Dirisoptimize.spikeLog=true" "-Dirisoptimize.glDebug=true"
```

- `irisoptimize.profileLog=true` — Log per-second GPU subpass and CPU timing breakdowns
- `irisoptimize.spikeLog=true` — Log frames exceeding `irisoptimize.spikeThresholdMs` (default: `20.0`)
- `irisoptimize.gcLog=true` — Enable JVM GC logging (`-Xlog:gc*`)
- `irisoptimize.glDebug=true` — Enable `GL_KHR_debug` synchronous error reporting

## License

Licensed under the [GNU Lesser General Public License v3.0 only](LICENSE) (`LGPL-3.0-only`). See [COPYING](COPYING) for the full GPLv3 terms.
