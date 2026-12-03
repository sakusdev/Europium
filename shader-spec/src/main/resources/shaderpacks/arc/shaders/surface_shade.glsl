#pragma once

// Arc Shader 0.15.2 (MIT) - GLSL 460 Core V-Buffer Surface Port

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
        return albedo * 1.85;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float ndotl = noShade ? 0.80 : max(dot(n, sunDir), 0.0);
    float dayMix = smoothstep(0.15, 0.85, skyBrightness);

    float sky = pow(clamp(light01.x, 0.0, 1.0), 1.38) * skyBrightness;
    float blk = pow(clamp(light01.y, 0.0, 1.0), 2.0);

    vec3 sunCol = mix(vec3(0.22, 0.34, 0.65), vec3(1.52, 1.30, 1.02), dayMix);
    vec3 skyFill = mix(vec3(0.06, 0.10, 0.22), vec3(0.28, 0.43, 0.68), dayMix) * clamp(n.y * 0.3 + 0.7, 0.25, 1.0);
    vec3 torchCol = vec3(1.85, 0.88, 0.34);

    vec3 lit = albedo * ((skyFill + sunCol * ndotl) * sky + torchCol * blk + vec3(0.022));

    float dist = length(camRelHit);
    float fog = clamp(1.0 - exp(-max(dist - 25.0, 0.0) * 0.0040), 0.0, 0.58) * (0.25 + 0.75 * light01.x);
    vec3 fogCol = mix(vec3(0.05, 0.08, 0.18), vec3(0.50, 0.68, 0.94), dayMix);
    return mix(lit, fogCol, fog);
}
