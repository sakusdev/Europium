#pragma once

// CTR VCR v1.4.5 (Apache-2.0) - GLSL 460 Core Post-Composite Port
// Ported from shaders/program/composite.fsh (barrel distortion, chroma shift, VHS grain, 4x4 Bayer dither).

float ctrBayer4x4(ivec2 px) {
    const float bayer[16] = float[16](
        0.0 / 16.0,  8.0 / 16.0,  2.0 / 16.0, 10.0 / 16.0,
       12.0 / 16.0,  4.0 / 16.0, 14.0 / 16.0,  6.0 / 16.0,
        3.0 / 16.0, 11.0 / 16.0,  1.0 / 16.0,  9.0 / 16.0,
       15.0 / 16.0,  7.0 / 16.0, 13.0 / 16.0,  5.0 / 16.0
    );
    ivec2 ip = ivec2(px.x & 3, px.y & 3);
    return bayer[ip.x + ip.y * 4];
}

float ctrHash(vec2 p, float t) {
    return fract(sin(dot(p + vec2(t * 0.071, t * 0.037), vec2(12.9898, 78.233))) * 43758.5453);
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
    vec2 dir = uv - vec2(0.5);
    float distSq = dot(dir, dir);
    float distortFactor = float(CRT_DISTORTION);
    vec2 warpedUv = clamp(vec2(0.5) + dir * (1.0 + distortFactor * distSq) * (1.0 - distortFactor / 3.0), vec2(0.0), vec2(1.0));
    ivec2 maxPx = dims - ivec2(1);
    ivec2 warpedPx = clamp(ivec2(warpedUv * vec2(dims)), ivec2(0), maxPx);

    vec3 center = (texelFetch(revDepthTex, warpedPx, 0).r > 0.0)
        ? texelFetch(hdrTex, warpedPx, 0).rgb
        : clamp(hdrColor, vec3(0.0), vec3(1.0));

    ivec2 leftPx = clamp(warpedPx + ivec2(-1, 0), ivec2(0), maxPx);
    ivec2 rightPx = clamp(warpedPx + ivec2(1, 0), ivec2(0), maxPx);
    float rCh = (texelFetch(revDepthTex, leftPx, 0).r > 0.0) ? texelFetch(hdrTex, leftPx, 0).r : center.r;
    float bCh = (texelFetch(revDepthTex, rightPx, 0).r > 0.0) ? texelFetch(hdrTex, rightPx, 0).b : center.b;
    vec3 sum = vec3(mix(center.r, rCh, 0.45), center.g, mix(center.b, bCh, 0.45));

    // Warm VCR phosphor tint
    sum *= vec3(1.03, 0.99, 0.95);

    float time = mod(float(u_Frame.currTick) + u_Frame.partialTick, 8192.0);
    float noise = ctrHash(warpedUv, time);
    sum += sum * (0.5 - noise) * 0.06;

#if CRT_SCANLINES == 1
    float scan = 0.92 + 0.08 * sin(float(pixel.y) * 3.14159265);
    sum *= scan;
#endif

    // Subtle 5-bit CRT color quantization with 4x4 Bayer dithering
    float dither = ctrBayer4x4(pixel) - 0.5;
    sum = floor(clamp(sum, vec3(0.0), vec3(1.0)) * 32.0 + dither) / 31.0;

    // Gentle CRT tube edge darkening
    float edgeMask = smoothstep(0.0, 0.03, warpedUv.x) * smoothstep(0.0, 0.03, 1.0 - warpedUv.x);
    return clamp(sum * mix(0.65, 1.0, edgeMask), vec3(0.0), vec3(1.0));
}
