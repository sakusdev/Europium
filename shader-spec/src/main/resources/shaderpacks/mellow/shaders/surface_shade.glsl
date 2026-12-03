#pragma once

// Mellow Shader v3.5 (MIT) - GLSL 460 Core V-Buffer Surface Port

vec3 mellowToLinear(vec3 c) {
    return pow(clamp(c, vec3(0.0), vec3(1.0)), vec3(2.2));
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
    vec3 albedo = mellowToLinear(albedoSrgb);
    if (emissive) {
        return albedo * 1.65;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float ndotl = noShade ? 0.78 : max(dot(n, sunDir), 0.0);
    float hemi = n.y * 0.25 + 0.75;
    float dayMix = smoothstep(0.15, 0.85, skyBrightness);

    float skyLvl = pow(clamp(light01.x, 0.0, 1.0), 1.45) * skyBrightness;
    float blkLvl = pow(clamp(light01.y, 0.0, 1.0), 2.1);

    vec3 sunCol = mix(vec3(0.24, 0.34, 0.62), vec3(1.38, 1.16, 0.90), dayMix);
    vec3 skyAmb = mix(vec3(0.08, 0.12, 0.22), vec3(0.36, 0.48, 0.66), dayMix) * hemi;
    vec3 blkCol = vec3(1.65, 0.82, 0.36);

    vec3 lit = albedo * ((skyAmb + sunCol * ndotl * 0.95) * skyLvl + blkCol * blkLvl + vec3(0.022));

    float dist = length(camRelHit);
    float fog = clamp(1.0 - exp(-max(dist - 28.0, 0.0) * 0.0038), 0.0, 0.58) * (0.25 + 0.75 * light01.x);
    vec3 fogCol = mix(vec3(0.07, 0.10, 0.19), vec3(0.56, 0.72, 0.92), dayMix);
    return mix(lit, fogCol, fog);
}
