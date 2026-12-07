#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.52

// MakeUp - Ultra Fast (LGPL-3.0-or-later) - GLSL 460 Core Post-Composite Port
// Ports custom_sigmoid (shaders/lib/tone_maps.glsl) and 5-tap sharpen (shaders/lib/post.glsl).

vec3 makeupCustomSigmoid(vec3 color) {
    vec3 c = max(color, vec3(0.0)) * 1.4;
    c = c / pow(pow(c, vec3(2.5)) + 1.0, vec3(0.4));
    return pow(max(c, vec3(0.0)), vec3(1.15));
}

vec3 makeupLinearToSrgb(vec3 c) {
    vec3 clamped = clamp(c, vec3(0.0), vec3(1.0));
    return mix(clamped * 12.92, 1.055 * pow(clamped, vec3(1.0 / 2.4)) - 0.055, greaterThan(clamped, vec3(0.0031308)));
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
    vec3 color = hdrColor;
#if MAKEUP_SHARPEN == 1
    ivec2 maxPx = dims - ivec2(1);
    ivec2 pL = clamp(pixel + ivec2(-1, 0), ivec2(0), maxPx);
    ivec2 pR = clamp(pixel + ivec2(1, 0), ivec2(0), maxPx);
    ivec2 pD = clamp(pixel + ivec2(0, -1), ivec2(0), maxPx);
    ivec2 pU = clamp(pixel + ivec2(0, 1), ivec2(0), maxPx);
    vec3 cL = (texelFetch(revDepthTex, pL, 0).r > 0.0) ? texelFetch(hdrTex, pL, 0).rgb : hdrColor;
    vec3 cR = (texelFetch(revDepthTex, pR, 0).r > 0.0) ? texelFetch(hdrTex, pR, 0).rgb : hdrColor;
    vec3 cD = (texelFetch(revDepthTex, pD, 0).r > 0.0) ? texelFetch(hdrTex, pD, 0).rgb : hdrColor;
    vec3 cU = (texelFetch(revDepthTex, pU, 0).r > 0.0) ? texelFetch(hdrTex, pU, 0).rgb : hdrColor;
    vec3 sharpened = max((11.0 * hdrColor - cL - cR - cD - cU) * 0.14285714, vec3(0.0));
    color = mix(hdrColor, sharpened, 0.42);
#endif
    color *= 1.12;
    vec3 mapped = makeupCustomSigmoid(color);
    float luma = dot(mapped, vec3(0.2126, 0.7152, 0.0722));
    mapped = clamp(mix(vec3(luma), mapped, 1.08), vec3(0.0), vec3(1.0));
    return makeupLinearToSrgb(mapped);
}
