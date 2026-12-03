# VanillAA (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/leo60228/VanillAA-Shaders (v1.3)
- Author: leo60228
- License: Mozilla Public License 2.0 (`MPL-2.0`, file headers preserved; CAS snippet MIT license by AMD)

Ported algorithms for `irisoptimize`:
- Faithful vanilla block lighting (`surface_shade.glsl`)
- AMD FidelityFX Contrast Adaptive Sharpening (`CAS`, ported from `shaders/final.fsh`) (`post_composite.glsl`).
