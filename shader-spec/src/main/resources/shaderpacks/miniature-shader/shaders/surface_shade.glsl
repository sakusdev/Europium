#pragma once

// Miniature Shader v2.19 (MIT) - GLSL 460 Core V-Buffer Surface Port
// Ported from shaders/common/getAmbientColor.glsl and shaders/common/getLightColor.vsh.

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
    vec3 albedoLin = pow(clamp(albedoSrgb, vec3(0.0), vec3(1.0)), vec3(2.2));
    if (emissive) {
        return albedoLin * 1.4;
    }

    float nLen = length(normal);
    vec3 n = (nLen > 1e-4) ? (normal / nLen) : vec3(0.0, 1.0, 0.0);
    float ndotl = noShade ? 0.88 : max(dot(n, sunDir), 0.0);
    float sunHeight = max(sunDir.y, 0.0) * 20.0 * skyBrightness;
    float sunRedness = 1.0 - clamp(0.2 * sunHeight - 3.929, 0.0, 1.0);
    vec3 moonColor = vec3(0.55, 0.68, 1.0);
    vec3 lightCol = (skyBrightness > 0.25)
        ? normalize(vec3(1.0 + clamp(sunRedness, 0.12, 1.0), 1.06, 1.0)) * 1.15
        : moonColor * 0.52;

    float sky = clamp(light01.x, 0.0, 1.0);
    lightCol = mix(vec3(dot(lightCol, vec3(0.299, 0.587, 0.114))), lightCol, sky);

    // 4th-order polynomial ambient boost from getAmbientColor.glsl
    float x = clamp(sky * skyBrightness, 0.0, 1.0);
    float poly = max(0.0, (((0.8494 * x + 0.9687) * x - 5.238) * x + 3.711) * x - 0.2864);
    float ambientScalar = min(1.0, x + poly * clamp(0.2 * sunHeight, 0.0, 1.0) * 0.35);

    vec3 torchCol = vec3(1.25, 0.78, 0.42) * pow(clamp(light01.y, 0.0, 1.0), 1.9);
    vec3 direct = lightCol * (ndotl * 0.85 + 0.15) * (sky * skyBrightness);
    vec3 lit = albedoLin * (direct + vec3(0.24, 0.30, 0.38) * ambientScalar + torchCol + vec3(0.03));

    float dist = length(camRelHit);
    float fog = clamp(1.0 - exp(-max(dist - 36.0, 0.0) * 0.0032), 0.0, 0.50);
    vec3 fogColor = mix(vec3(0.07, 0.09, 0.18), vec3(0.54, 0.71, 0.94), smoothstep(0.2, 0.85, skyBrightness));
    return mix(lit, fogColor, fog * (0.3 + 0.7 * sky));
}
