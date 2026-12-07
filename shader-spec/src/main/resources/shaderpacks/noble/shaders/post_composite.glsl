#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.55

// Noble Shaders v1.9.9 (GPL-3.0-only) - GLSL 460 Core Post-Composite Port
// Inspired by Belmu's color_grading.glsl (AgX + Purkinje + soft highlight bloom).

const mat3 NOBLE_AGX_IN = mat3(
    0.84247906, 0.07843360, 0.07922375,
    0.04232824, 0.87846864, 0.07916613,
    0.04237565, 0.07843360, 0.87914297
);
const mat3 NOBLE_AGX_OUT = mat3(
    1.19687900, -0.09802088, -0.09902975,
    -0.05289685, 1.15190313, -0.09896118,
    -0.05297163, -0.09804345, 1.15107367
);

vec3 nobleAgxTransform(vec3 val) {
    val = max(NOBLE_AGX_IN * max(val, vec3(0.0)), vec3(1e-10));
    val = clamp((log2(val) + 12.47393) / 16.50, 0.0, 1.0);
    vec3 x2 = val * val;
    vec3 x4 = x2 * x2;
    val = 15.5 * x4 * x2 - 40.14 * x4 * val + 31.96 * x4 - 6.868 * x2 * val + 0.4298 * x2 + 0.1191 * val - 0.00232;
    return clamp(NOBLE_AGX_OUT * clamp(val, vec3(0.0), vec3(1.0)), vec3(0.0), vec3(1.0));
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
    vec3 bloom = vec3(0.0);
    for (int ox = -2; ox <= 2; ox += 4) {
        for (int oy = -2; oy <= 2; oy += 4) {
            ivec2 sp = clamp(pixel + ivec2(ox, oy), ivec2(0), maxPx);
            if (texelFetch(revDepthTex, sp, 0).r > 0.0) {
                bloom += max(texelFetch(hdrTex, sp, 0).rgb - vec3(0.8), vec3(0.0));
            }
        }
    }
    vec3 col = max(hdrColor, vec3(0.0)) + bloom * 0.09;
#if NOBLE_PURKINJE == 1
    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
    float rodWeight = 1.0 - smoothstep(0.0, 0.07, luma);
    col = mix(col, vec3(luma) * vec3(0.58, 0.72, 1.12), 0.45 * rodWeight);
#endif
    vec3 agxOut = nobleAgxTransform(col * 1.10);
    float agxLuma = dot(agxOut, vec3(0.2126, 0.7152, 0.0722));
    agxOut = clamp(mix(vec3(agxLuma), agxOut, 1.12), vec3(0.0), vec3(1.0));
    return pow(agxOut, vec3(1.0 / 2.2));
}
