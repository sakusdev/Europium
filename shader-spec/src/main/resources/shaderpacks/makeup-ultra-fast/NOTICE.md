# MakeUp - Ultra Fast (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/javiergcim/MakeUpUltraFast (v9.6b)
- Author: Javier Garduño
- License: GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`)

Ported algorithms for `irisoptimize`:
- Surface warm sunlight / cool shadow ambient + warm torch curve + exponential sky haze (`surface_shade.glsl`)
- MakeUp `custom_sigmoid` filmic curve (`1.4 * c / pow(pow(c, 2.5) + 1.0, 0.4)` -> `pow(..., 1.15)`), Oklab vibrance boost, and 5-tap sharpen (`post_composite.glsl`).
