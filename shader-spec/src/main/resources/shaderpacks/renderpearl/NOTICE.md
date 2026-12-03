# RenderPearl (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/Luracasmus/renderpearl (v2.8.0-beta.4)
- Author: Luracasmus
- License: MIT License (`MIT`)

Ported algorithms for `irisoptimize`:
- Linear PBR sunlight, Schlick Fresnel grazing sky sheen, and Blinn-Phong solar specular highlight (`surface_shade.glsl`)
- Uchimura 2017 tonemapping operator (ported from `shaders/lib/tonemap.glsl`) (`post_composite.glsl`).
