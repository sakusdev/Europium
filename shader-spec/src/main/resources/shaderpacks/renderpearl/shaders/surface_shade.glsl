#pragma once

// RenderPearl 2.8.0 (MIT) - GLSL 460 Core V-Buffer Surface Port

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
        return albedo * 1.9;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float dist = max(length(camRelHit), 1e-4);
    vec3 viewDir = -camRelHit / dist;
    float ndotl = noShade ? 0.78 : max(dot(n, sunDir), 0.0);
    float dayMix = smoothstep(0.15, 0.85, skyBrightness);

    float sky = pow(clamp(light01.x, 0.0, 1.0), 1.4) * skyBrightness;
    float blk = pow(clamp(light01.y, 0.0, 1.0), 2.1);

    vec3 sunCol = mix(vec3(0.24, 0.34, 0.62), vec3(1.55, 1.38, 1.15), dayMix);
    vec3 ambCol = mix(vec3(0.07, 0.11, 0.22), vec3(0.32, 0.46, 0.70), dayMix) * clamp(n.y * 0.35 + 0.65, 0.25, 1.0);
    vec3 blkCol = vec3(1.75, 0.85, 0.38);

    vec3 lit = albedo * ((ambCol + sunCol * ndotl) * sky + blkCol * blk + vec3(0.02));

#if RENDERPEARL_SPECULAR == 1
    if (!noShade && sky > 0.15) {
        vec3 halfVec = normalize(sunDir + viewDir);
        float ndoth = max(dot(n, halfVec), 0.0);
        float ndotv = clamp(dot(n, viewDir), 0.0, 1.0);
        float fresnel = 0.04 + 0.96 * pow(1.0 - ndotv, 5.0);
        lit += sunCol * pow(ndoth, 24.0) * fresnel * sky * 0.45;
    }
#endif

    float fog = clamp(1.0 - exp(-max(dist - 30.0, 0.0) * 0.0036), 0.0, 0.56) * (0.25 + 0.75 * light01.x);
    vec3 fogCol = mix(vec3(0.05, 0.08, 0.18), vec3(0.52, 0.69, 0.92), dayMix);
    return mix(lit, fogCol, fog);
}
