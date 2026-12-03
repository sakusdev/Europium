#pragma once

// E-LITE Shaders ELT515 (LGPL-3.0-or-later) - GLSL 460 Core V-Buffer Surface Port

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
        return albedo * 1.55;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float ndotl = noShade ? 0.85 : max(dot(n, sunDir), 0.0);
    float dayMix = smoothstep(0.18, 0.85, skyBrightness);

    float sky = pow(clamp(light01.x, 0.0, 1.0), 1.35) * skyBrightness;
    float blk = pow(clamp(light01.y, 0.0, 1.0), 1.9);

    vec3 directCol = mix(vec3(0.28, 0.40, 0.68), vec3(1.34, 1.14, 0.92), dayMix);
    vec3 ambCol = mix(vec3(0.07, 0.11, 0.22), vec3(0.26, 0.36, 0.56), dayMix);
    vec3 torchCol = vec3(1.50, 0.78, 0.32);

    vec3 lit = albedo * ((ambCol + directCol * ndotl) * sky + torchCol * blk + vec3(0.025));

    float dist = length(camRelHit);
    float fog = clamp(1.0 - exp(-max(dist - 22.0, 0.0) * 0.0046), 0.0, 0.60);
    vec3 fogCol = mix(vec3(0.06, 0.08, 0.17), vec3(0.48, 0.65, 0.90), dayMix);
    return mix(lit, fogCol, fog * (0.3 + 0.7 * light01.x));
}
