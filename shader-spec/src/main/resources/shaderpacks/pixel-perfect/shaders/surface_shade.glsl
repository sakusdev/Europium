#pragma once

// Pixel Perfect 1.5.2 (LGPL-3.0-or-later) - GLSL 460 Core V-Buffer Surface Port
// Inspired by shaders/lib/shading/calculate_lighting.glsl.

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
    vec3 albedo = mix(
        albedoSrgb / 12.92,
        pow(max((albedoSrgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)),
        greaterThan(albedoSrgb, vec3(0.04045))
    );
    if (emissive) {
        return albedo * 1.8;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float dist = max(length(camRelHit), 1e-4);
    vec3 viewDir = -camRelHit / dist;
    float sunShading = noShade ? 0.78 : max(dot(n, sunDir), 0.0);
    float dayMix = smoothstep(0.15, 0.85, skyBrightness);

    float lmSky = light01.x * light01.x * skyBrightness;
    float lmBlk = light01.y * light01.y;

    vec3 sunCol = mix(vec3(0.22, 0.30, 0.56), vec3(1.48, 1.36, 1.18), dayMix);
    vec3 ambCol = mix(vec3(0.07, 0.10, 0.20), vec3(0.32, 0.42, 0.58), dayMix);
    vec3 torchCol = mix(vec3(1.65, 0.78, 0.34), vec3(1.85, 1.25, 0.85), sqrt(clamp(light01.y, 0.0, 1.0)));

    vec3 lit = albedo * ((ambCol + sunCol * sunShading) * lmSky + torchCol * lmBlk + vec3(0.025));

#if PP_SPECULAR == 1
    if (!noShade && lmSky > 0.2) {
        vec3 halfV = normalize(sunDir + viewDir);
        float spec = pow(max(dot(n, halfV), 0.0), 6.0);
        float ndotv = clamp(dot(n, viewDir), 0.0, 1.0);
        float fresnel = mix(0.04, 1.0, pow(1.0 - ndotv, 5.0));
        lit += sunCol * spec * fresnel * lmSky * 0.12;
    }
#endif

    float fog = clamp(1.0 - exp(-max(dist - 32.0, 0.0) * 0.0034), 0.0, 0.55) * (0.25 + 0.75 * light01.x);
    vec3 fogCol = mix(vec3(0.06, 0.09, 0.19), vec3(0.54, 0.72, 0.94), dayMix);
    return mix(lit, fogCol, fog);
}
