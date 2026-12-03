#pragma once

// Miniature Shader v2.19 (MIT) - GLSL 460 Core Post-Composite Port

vec3 irisPackPostProcess(
    sampler2D hdrTex,
    sampler2D revDepthTex,
    vec2 uv,
    ivec2 pixel,
    ivec2 dims,
    float revZ,
    vec3 hdrColor
) {
    vec3 c = max(hdrColor, vec3(0.0));
    // Crisp filmic rolloff + subtle miniature vignette & saturation lift
    vec3 mapped = (c * (2.35 * c + 0.04)) / (c * (2.20 * c + 0.58) + 0.12);
    float luma = dot(mapped, vec3(0.2126, 0.7152, 0.0722));
    mapped = mix(vec3(luma), mapped, 1.15);
    vec2 centered = uv - vec2(0.5);
    float vig = smoothstep(0.95, 0.35, dot(centered, centered));
    mapped *= mix(0.88, 1.0, vig);
    return pow(clamp(mapped, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
}
