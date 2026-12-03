# Mellow Shader (GLSL 460 Core V-Buffer Port)

- Upstream: https://codeberg.org/TheCMK/mellow-shader (v3.5)
- Author: TheCMK
- License: MIT License (`MIT`)

Ported algorithms for `irisoptimize`:
- Soft warm atmospheric shading + warm blocklight + smooth horizon haze (`surface_shade.glsl`)
- `purkinje_effect` scotopic night blue shift, `agxPunchy` display transform, `apply_vibrance`, and soft bloom glow from `tonemap_operators.glsl` / `tonemap.glsl` (`post_composite.glsl`).
