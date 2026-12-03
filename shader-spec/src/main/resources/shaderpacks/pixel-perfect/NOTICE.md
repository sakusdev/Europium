# Pixel Perfect (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/kolgushev/Pixel-Perfect-B (v1.5.2)
- Author: kolgushev
- License: GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`)

Ported algorithms for `irisoptimize`:
- `calculate_lighting.glsl`: solar/lunar normal lighting, torch power curve, and optional Blinn-Phong solar specular with Schlick Fresnel reflectance (`surface_shade.glsl`)
- `tonemapping.glsl`: `uncharted2_filmic` (`W = 11.2`, `exposure_bias = 2.0`) and `linear_to_srgb` (`post_composite.glsl`).
