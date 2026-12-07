#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.42

// Arc Shader 0.15.2 (MIT) - GLSL 460 Core Post-Composite Port
// Ported from shaders/lib/camera/tonemap.glsl (tonemap_HejlBurgess / tonemap_Tech).

vec3 arcTonemapHejlBurgess(vec3 color) {
    const float f = 1.0 / 1.1;
    vec3 t = max(vec3(0.0), color * f - 0.0008);
    return (t * (6.2 * t + 0.5)) / max(t * (6.2 * t + 1.7) + 0.06, vec3(1e-4));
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
    for (int ox = -1; ox <= 1; ox += 2) {
        for (int oy = -1; oy <= 1; oy += 2) {
            ivec2 sp = clamp(pixel + ivec2(ox * 2, oy * 2), ivec2(0), maxPx);
            if (texelFetch(revDepthTex, sp, 0).r > 0.0) {
                bloom += max(texelFetch(hdrTex, sp, 0).rgb - vec3(0.70), vec3(0.0));
            }
        }
    }
    vec3 col = max(hdrColor, vec3(0.0)) + bloom * 0.075;
#if ARC_TONEMAP_HEJL_BURGESS == 1
    // Hejl-Burgess outputs gamma-encoded display values directly
    return clamp(arcTonemapHejlBurgess(col * 1.12), vec3(0.0), vec3(1.0));
#else
    return pow(clamp(col / (col + 0.6), vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
#endif
}
