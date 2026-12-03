# Arc Shader (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/Null-MC/Arc-Shader (v0.15.2)
- Author: Null-MC
- License: MIT License (`MIT`)

Ported algorithms for `irisoptimize`:
- Stylized warm directional sun + skylight fill + rich orange torchlight (`surface_shade.glsl`)
- Ported `tonemap_HejlBurgess` / `tonemap_Tech` curve from `shaders/lib/camera/tonemap.glsl` + highlight bloom glow (`post_composite.glsl`).
