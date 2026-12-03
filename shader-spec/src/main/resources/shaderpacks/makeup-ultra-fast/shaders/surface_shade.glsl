#pragma once

// MakeUp - Ultra Fast (LGPL-3.0-or-later) - GLSL 460 Core V-Buffer Surface Port
// Based on color conversion and directional/torch balance from MakeUpUltraFast 9.6b.

vec3 makeupSrgbToLinear(vec3 c) {
    return mix(c / 12.92, pow(max((c + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), greaterThan(c, vec3(0.04045)));
}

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
    vec3 albedoLin = makeupSrgbToLinear(clamp(albedoSrgb, vec3(0.0), vec3(1.0)));
    if (emissive) {
        return albedoLin * 1.45;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float ndotl = noShade ? 0.85 : max(dot(n, sunDir), 0.0);
    float dayFactor = smoothstep(0.18, 0.85, skyBrightness);

    float skyFactor = pow(clamp(light01.x, 0.0, 1.0), 1.35) * skyBrightness;
    float blockFactor = pow(clamp(light01.y, 0.0, 1.0), 1.85);

    vec3 sunColor = mix(vec3(0.30, 0.42, 0.68), vec3(1.22, 1.08, 0.90), dayFactor);
    vec3 shadowColor = mix(vec3(0.09, 0.13, 0.24), vec3(0.32, 0.42, 0.58), dayFactor);
    vec3 torchColor = vec3(1.35, 0.72, 0.34);

    float caveMin = 0.028;
    vec3 skyLit = (shadowColor + sunColor * ndotl * 0.92) * skyFactor;
    vec3 lightAccum = skyLit + torchColor * blockFactor + vec3(caveMin);
    vec3 lit = albedoLin * lightAccum;

    float dist = length(camRelHit);
    float fogFactor = (1.0 - exp(-max(dist - 24.0, 0.0) * 0.0042)) * 0.52 * (0.35 + 0.65 * light01.x);
    vec3 fogColor = mix(vec3(0.06, 0.09, 0.18), vec3(0.50, 0.66, 0.88), dayFactor);
    return mix(lit, fogColor, clamp(fogFactor, 0.0, 0.65));
}
