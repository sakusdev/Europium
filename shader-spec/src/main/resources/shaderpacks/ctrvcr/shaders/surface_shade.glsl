#pragma once

// CTR VCR v1.4.5 (Apache-2.0) - GLSL 460 Core V-Buffer Surface Port

vec3 irisPackShadeSurface(
    vec3 albedoSrgb,
    vec3 normal,
    vec3 camRelHit,
    vec3 worldPos,
    vec2 light01,
    bool emissive,
    bool noShade,
    bool isCutout,
    float skyBrightness,
    vec3 sunDir
) {
    fp16 dirShade = (noShade || emissive)
        ? fp16(1.0)
        : computeVanillaDirectionalShade(fp16vec3(normal));
    fp16vec3 lightColor = emissive
        ? fp16vec3(1.0)
        : computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), fp16(skyBrightness));

    vec3 baseCol = clamp(albedoSrgb * vec3(lightColor) * float(dirShade), vec3(0.0), vec3(1.0));
    float dist = length(camRelHit);
    float haze = clamp((dist - 28.0) / 140.0, 0.0, 0.45);
    return mix(baseCol, vec3(0.58, 0.62, 0.70) * skyBrightness, haze);
}
