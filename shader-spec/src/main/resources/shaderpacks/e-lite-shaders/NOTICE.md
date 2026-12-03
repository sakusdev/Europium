# E-LITE Shaders (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/EntokitoDezonze/E-LITE-shaders (vELT515)
- Author: EntokitoDezonze (based on MakeUp - Ultra Fast by Javier Garduño)
- License: GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`)

Ported algorithms for `irisoptimize`:
- High-contrast sunlight & cool ambient shadow lighting + atmospheric sky haze (`surface_shade.glsl`)
- Ported `fakeBloom`, clamped 5-tap `sharpen` (`delta = 1.0666`, `light_mask`), `vignette`, and MakeUp `custom_sigmoid` (`post_composite.glsl`).
