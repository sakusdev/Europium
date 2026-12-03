#pragma once

// Noble Shaders v1.9.9 (GPL-3.0-only) - GLSL 460 Core V-Buffer Surface Port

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
    vec3 albedo = pow(clamp(albedoSrgb, vec3(0.0), vec3(1.0)), vec3(2.2));
    if (emissive) {
        return albedo * 2.2;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float ndotl = noShade ? 0.72 : max(dot(n, sunDir), 0.0);
    float skyDot = clamp(n.y * 0.5 + 0.5, 0.15, 1.0);
    float dayMix = smoothstep(0.15, 0.85, skyBrightness);

    float sky = pow(clamp(light01.x, 0.0, 1.0), 1.5) * skyBrightness;
    float block = pow(clamp(light01.y, 0.0, 1.0), 2.3);

    vec3 sunIrrad = mix(vec3(0.18, 0.25, 0.48), vec3(1.75, 1.48, 1.15), dayMix);
    vec3 skyIrrad = mix(vec3(0.05, 0.08, 0.18), vec3(0.30, 0.44, 0.72), dayMix) * skyDot;
    vec3 torchIrrad = vec3(2.15, 0.92, 0.36);

    vec3 lit = albedo * ((skyIrrad + sunIrrad * ndotl) * sky + torchIrrad * block + vec3(0.018));

    float dist = length(camRelHit);
    vec3 rayDir = (dist > 1e-4) ? (camRelHit / dist) : vec3(0.0, 0.0, 1.0);
    float voL = max(dot(rayDir, sunDir), 0.0);
    float airDensity = clamp(1.0 - exp(-max(dist - 20.0, 0.0) * 0.0045), 0.0, 0.62);
    vec3 scatterCol = mix(vec3(0.04, 0.07, 0.16), vec3(0.45, 0.64, 0.94), dayMix)
                    + vec3(0.42, 0.28, 0.14) * pow(voL, 6.0) * dayMix;
    return mix(lit, scatterCol, airDensity * (0.2 + 0.8 * light01.x));
}
