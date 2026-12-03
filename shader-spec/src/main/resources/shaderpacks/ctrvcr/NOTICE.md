# CTR VCR (GLSL 460 Core V-Buffer Port)

- Upstream: https://github.com/millennIumAMbiguity/ctrvcr (v1.4.5)
- Author: millennIumAMbiguity
- License: Apache License 2.0 (`Apache-2.0`)

Ported algorithms for `irisoptimize`:
- Warm vintage VCR lighting (`surface_shade.glsl`)
- Ported from `shaders/program/composite.fsh`: CRT barrel curvature distortion, subtle pixel quantization, RGB phosphor chromatic aberration, animated VHS tape grain (`u_Frame.currTick + u_Frame.partialTick`), scanlines, and 4x4 Bayer ordered dithering (`post_composite.glsl`).
