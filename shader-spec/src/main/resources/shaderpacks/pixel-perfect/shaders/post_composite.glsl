#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.0

// Pixel Perfect 1.5.2 (LGPL-3.0-or-later) - GLSL 460 Core Post-Composite Port
// Ported from shaders/lib/color/tonemapping.glsl (uncharted2_filmic & linear_to_srgb).

vec3 ppUncharted2Partial(vec3 x) {
    const float a = 0.15;
    const float b = 0.50;
    const float c = 0.10;
    const float d = 0.20;
    const float e = 0.02;
    const float f = 0.30;
    return ((x * (a * x + c * b) + d * e) / (x * (a * x + b) + d * f)) - e / f;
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
    vec3 v = max(hdrColor, vec3(0.0));
    const float exposureBias = 2.0;
    vec3 curr = ppUncharted2Partial(v * exposureBias);
    vec3 whiteScale = vec3(1.0) / ppUncharted2Partial(vec3(11.2));
    vec3 mapped = clamp(curr * whiteScale, vec3(0.0), vec3(1.0));
    return mix(mapped * 12.92, 1.055 * pow(mapped, vec3(1.0 / 2.4)) - 0.055, greaterThan(mapped, vec3(0.0031308)));
}
