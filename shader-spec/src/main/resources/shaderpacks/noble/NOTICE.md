# Noble Shaders (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/BelmuTM/NobleRT (v1.9.9)
- Author: Belmu
- License: GNU General Public License v3.0 only (`GPL-3.0-only`)

Ported algorithms for `irisoptimize`:
- Physically inspired linear sky/sun irradiance + warm torch falloff + Rayleigh/Mie-tinted atmospheric fog (`surface_shade.glsl`)
- Scotopic Purkinje shift, highlight bloom contribution, AgX filmic tonemapping, and soft filmic exposure from `programs/post/color_grading.glsl` (`post_composite.glsl`).
