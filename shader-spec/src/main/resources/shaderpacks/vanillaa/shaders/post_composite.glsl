#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.0

// This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
// If a copy of the MPL was not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
//
// Includes FidelityFX CAS ported from VanillAA shaders/final.fsh:
// Copyright (c) 2017-2019 Advanced Micro Devices, Inc. All rights reserved. (MIT License)

vec3 vanillaaFetchNeighbor(sampler2D hdrTex, sampler2D revDepthTex, ivec2 px, ivec2 maxPx, vec3 fallbackCol) {
    ivec2 cpx = clamp(px, ivec2(0), maxPx);
    return (texelFetch(revDepthTex, cpx, 0).r > 0.0) ? texelFetch(hdrTex, cpx, 0).rgb : fallbackCol;
}

vec3 irisPackPostProcess(
    sampler2D hdrTex,
    sampler2D revDepthTex,
    vec2 uv,
    ivec2 pixel,
    ivec2 dims,
    float revZ,
    vec3 hdrColor
) {
    ivec2 maxPx = dims - ivec2(1);
    vec3 a = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(-1, -1), maxPx, hdrColor);
    vec3 b = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2( 0, -1), maxPx, hdrColor);
    vec3 c = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2( 1, -1), maxPx, hdrColor);
    vec3 d = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(-1,  0), maxPx, hdrColor);
    vec3 e = clamp(hdrColor, vec3(0.0), vec3(1.0));
    vec3 f = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2( 1,  0), maxPx, hdrColor);
    vec3 g = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(-1,  1), maxPx, hdrColor);
    vec3 h = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2( 0,  1), maxPx, hdrColor);
    vec3 i = vanillaaFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2( 1,  1), maxPx, hdrColor);

    vec3 mnRGB = min(min(min(d, e), min(f, b)), h);
    mnRGB += min(min(min(mnRGB, a), min(g, c)), i);
    vec3 mxRGB = max(max(max(d, e), max(f, b)), h);
    mxRGB += max(max(max(mxRGB, a), max(g, c)), i);

    vec3 safeMx = max(mxRGB, vec3(1e-4));
    vec3 ampRGB = clamp(min(mnRGB, 2.0 - mxRGB) / safeMx, vec3(0.0), vec3(1.0));
    ampRGB = inversesqrt(max(ampRGB, vec3(1e-4)));
    float peak = 8.0 - 3.0 * clamp(float(CAS_AMOUNT), 0.0, 1.0);
    vec3 wRGB = -1.0 / (ampRGB * peak);
    vec3 rcpWeight = 1.0 / max(1.0 + 4.0 * wRGB, vec3(1e-4));
    vec3 window = (b + d) + (f + h);
    return clamp((window * wRGB + e) * rcpWeight, vec3(0.0), vec3(1.0));
}
