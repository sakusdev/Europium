# Miniature Shader (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/mateuskreuch/minecraft-miniature-shader (v2.19)
- Author: mateuskreuch
- License: MIT License (`MIT`)

Ported algorithms for `irisoptimize`:
- `getAmbientColor.glsl` 4th-degree sunlight ambient boost polynomial + `getLightColor.vsh` `sunRedness` solar/lunar color balance (`surface_shade.glsl`)
- Clean vivid miniature saturation & soft edge focus (`post_composite.glsl`).
