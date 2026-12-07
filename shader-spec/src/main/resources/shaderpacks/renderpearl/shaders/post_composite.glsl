#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.42

// RenderPearl 2.8.0 (MIT) - GLSL 460 Core Post-Composite Port
// Uchimura 2017 tonemapping ported from shaders/lib/tonemap.glsl (Damien Seguin MIT snippet).

vec3 irisPackPostProcess(
    sampler2D hdrTex,
    sampler2D revDepthTex,
    vec2 uv,
    ivec2 pixel,
    ivec2 dims,
    float revZ,
    vec3 hdrColor
) {
    vec3 color = max(hdrColor, vec3(0.0)) * 1.18;
    vec3 w0 = vec3(1.0) - smoothstep(0.0, 0.22, color);
    vec3 w2 = step(0.532, color);
    const float a = pow(0.22, -0.33);
    vec3 toe = a * pow(max(color, vec3(1e-6)), vec3(1.33)) * w0;
    vec3 linearPart = color * (vec3(1.0) - w0 - w2);
    vec3 shoulder = (vec3(1.0) - exp(0.532 / 0.468 - color / 0.468) * 0.468) * w2;
    vec3 mapped = clamp(toe + linearPart + shoulder, vec3(0.0), vec3(1.0));
    return pow(mapped, vec3(1.0 / 2.2));
}
