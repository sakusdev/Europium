#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.42

// Mellow Shader v3.5 (MIT) - GLSL 460 Core Post-Composite Port
// Ported from shaders/lib/tonemap_operators.glsl & shaders/lib/tonemap.glsl.

const mat3 MELLOW_SRGB_TO_REC2020 = mat3(
    0.6274, 0.0691, 0.0164,
    0.3293, 0.9195, 0.0880,
    0.0433, 0.0113, 0.8956
);
const mat3 MELLOW_REC2020_TO_SRGB = mat3(
    1.6605, -0.1246, -0.0182,
    -0.5876, 1.1329, -0.1006,
    -0.0728, -0.0083, 1.1187
);
const mat3 MELLOW_AGX_INSET = mat3(
    0.85662715, 0.13731897, 0.11189821,
    0.09512124, 0.76124199, 0.07679942,
    0.04825161, 0.10143904, 0.81130237
);
const mat3 MELLOW_AGX_OUTSET = mat3(
    1.12710058, -0.14132976, -0.14132976,
    -0.11060664, 1.15782370, -0.11060664,
    -0.01649394, -0.01649394, 1.25193641
);

vec3 mellowPurkinje(vec3 col) {
    const mat3 XYZ_MAT = mat3(
        0.5149, 0.3654, 0.0248,
        0.3244, 0.6704, 0.1248,
        0.1607, 0.0642, 0.8504
    );
    vec3 xyz = XYZ_MAT * max(col, vec3(0.0));
    float scotopic = xyz.y * (1.33 * (1.0 + (xyz.y + xyz.z) / (xyz.x + 0.0001)) - 1.68);
    vec3 nightCol = max(scotopic, 0.0) * vec3(0.6, 0.7, 1.1);
    float blendFactor = 1.0 - smoothstep(0.0, 0.09, max(scotopic, 0.0));
    return mix(col, nightCol, 0.55 * blendFactor);
}

vec3 mellowAgxPunchy(vec3 color) {
    color = MELLOW_SRGB_TO_REC2020 * max(color, vec3(0.0));
    color = max(MELLOW_AGX_INSET * color, vec3(1e-10));
    color = clamp((clamp(log2(color), -12.47393, 4.026069) + 12.47393) / 16.50, 0.0, 1.0);
    vec3 x2 = color * color;
    vec3 x4 = x2 * x2;
    color = 15.5 * x4 * x2 - 40.14 * x4 * color + 31.96 * x4 - 6.868 * x2 * color + 0.4298 * x2 + 0.1191 * color - 0.00232;
    color = pow(clamp(color, vec3(0.0), vec3(1.0)), vec3(1.35));
    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
    color = luma + 1.32 * (color - luma);
    color = MELLOW_AGX_OUTSET * max(color, vec3(0.0));
    color = pow(max(color, vec3(0.0)), vec3(2.2));
    return clamp(MELLOW_REC2020_TO_SRGB * color, vec3(0.0), vec3(1.0));
}

vec3 mellowVibrance(vec3 color, float intensity) {
    float mn = min(color.r, min(color.g, color.b));
    float mx = max(color.r, max(color.g, color.b));
    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
    float sat = (1.0 - clamp(mx - mn, 0.0, 1.0)) * clamp(1.0 - mx, 0.0, 1.0) * luma * 5.0;
    return mix(color, mix(vec3((mn + mx) * 0.5), color, intensity), sat);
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
    ivec2 maxPx = dims - ivec2(1);
    vec3 bloom = vec3(0.0);
    for (int ox = -1; ox <= 1; ox += 2) {
        for (int oy = -1; oy <= 1; oy += 2) {
            ivec2 sp = clamp(pixel + ivec2(ox * 2, oy * 2), ivec2(0), maxPx);
            if (texelFetch(revDepthTex, sp, 0).r > 0.0) {
                vec3 tap = texelFetch(hdrTex, sp, 0).rgb;
                bloom += max(tap - vec3(0.75), vec3(0.0));
            }
        }
    }
    vec3 color = hdrColor + bloom * 0.08;
#if MELLOW_PURKINJE == 1
    color = mellowPurkinje(color);
#endif
    color = mellowAgxPunchy(color * 1.15);
    color = mellowVibrance(color, 1.18);
    return pow(clamp(color, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
}
