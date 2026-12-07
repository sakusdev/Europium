#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.45

// E-LITE Shaders ELT515 (LGPL-3.0-or-later) - GLSL 460 Core Post-Composite Port
// Ported from shaders/lib/post_processing.glsl (fakeBloom, clamped sharpen, vignette) + custom_sigmoid.

vec3 eliteFetchNeighbor(sampler2D hdrTex, sampler2D revDepthTex, ivec2 px, ivec2 maxPx, vec3 fallbackCol) {
    ivec2 cpx = clamp(px, ivec2(0), maxPx);
    return (texelFetch(revDepthTex, cpx, 0).r > 0.0) ? texelFetch(hdrTex, cpx, 0).rgb : fallbackCol;
}

vec3 eliteCustomSigmoid(vec3 c) {
    vec3 x = max(c, vec3(0.0)) * 1.42;
    x = x / pow(pow(x, vec3(2.5)) + 1.0, vec3(0.4));
    return pow(max(x, vec3(0.0)), vec3(1.12));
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
    vec3 leftC = eliteFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(-1, 0), maxPx, hdrColor);
    vec3 rightC = eliteFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(1, 0), maxPx, hdrColor);
    vec3 topC = eliteFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(0, -1), maxPx, hdrColor);
    vec3 botC = eliteFetchNeighbor(hdrTex, revDepthTex, pixel + ivec2(0, 1), maxPx, hdrColor);

    vec3 minC = min(hdrColor, min(min(leftC, rightC), min(topC, botC)));
    vec3 maxC = max(hdrColor, max(max(leftC, rightC), max(topC, botC)));
    vec3 blurred = (hdrColor + leftC + rightC + topC + botC) * 0.2;
    vec3 highPass = hdrColor - blurred;
    vec3 sharpened = clamp(hdrColor + highPass * float(ELITE_SHARP_FORCE), minC / 1.0666, maxC * 1.0666);

    float lum = dot(hdrColor, vec3(0.2126, 0.7152, 0.0722));
    float lightMask = smoothstep(0.05, 0.15, lum) * smoothstep(0.95, 0.85, lum);
    vec3 col = mix(hdrColor, sharpened, lightMask);

    // fakeBloom + vignette from E-LITE post_processing.glsl
    col = col + max(col - 0.72, vec3(0.0)) * 0.12 * float(ELITE_BLOOM_STRENGTH);
    col = eliteCustomSigmoid(col);
    float vigDist = length((uv - 0.5) * 1.15);
    col *= mix(0.90, 1.0, smoothstep(0.8, 0.4, vigDist));

    return mix(clamp(col, vec3(0.0), vec3(1.0)) * 12.92,
               1.055 * pow(clamp(col, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.4)) - 0.055,
               greaterThan(clamp(col, vec3(0.0), vec3(1.0)), vec3(0.0031308)));
}
