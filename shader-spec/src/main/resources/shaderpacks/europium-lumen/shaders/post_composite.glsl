#pragma once
#define IRIS_PACK_GODRAY_STRENGTH 0.0

// Europium Lumen — Contrast-Adaptive Sharpening + AgX Punchy Filmic Tone Mapping +
// Subtle Optical Vignette & Exact sRGB OETF.
// 5-Mip Dual-Kawase Bloom and Histogram Auto-Exposure are already applied in HDR space (Pass 9a).

const mat3 LUMEN_SRGB_TO_REC2020 = mat3(
    0.6274, 0.0691, 0.0164,
    0.3293, 0.9195, 0.0880,
    0.0433, 0.0113, 0.8956
);
const mat3 LUMEN_REC2020_TO_SRGB = mat3(
    1.6605, -0.1246, -0.0182,
    -0.5876, 1.1329, -0.1006,
    -0.0728, -0.0083, 1.1187
);
const mat3 LUMEN_AGX_INSET = mat3(
    0.85662715, 0.13731897, 0.11189821,
    0.09512124, 0.76124199, 0.07679942,
    0.04825161, 0.10143904, 0.81130237
);
const mat3 LUMEN_AGX_OUTSET = mat3(
    1.12710058, -0.14132976, -0.14132976,
    -0.11060664, 1.15782370, -0.11060664,
    -0.01649394, -0.01649394, 1.25193641
);

vec3 lumenAgxFilmic(vec3 color) {
    color = LUMEN_SRGB_TO_REC2020 * max(color, vec3(0.0));
    color = max(LUMEN_AGX_INSET * color, vec3(1e-10));
    color = clamp((clamp(log2(color), -12.47393, 4.026069) + 12.47393) / 16.50, 0.0, 1.0);
    vec3 x2 = color * color;
    vec3 x4 = x2 * x2;
    color = 15.5 * x4 * x2 - 40.14 * x4 * color + 31.96 * x4 - 6.868 * x2 * color + 0.4298 * x2 + 0.1191 * color - 0.00232;
    // Gentle punchy contrast + photorealistic saturation preservation
    color = pow(clamp(color, vec3(0.0), vec3(1.0)), vec3(1.22));
    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
    color = luma + 1.18 * (color - luma);
    color = LUMEN_AGX_OUTSET * max(color, vec3(0.0));
    color = pow(max(color, vec3(0.0)), vec3(2.2));
    return clamp(LUMEN_REC2020_TO_SRGB * color, vec3(0.0), vec3(1.0));
}

vec3 lumenLinearToSrgb(vec3 c) {
    vec3 clamped = clamp(c, vec3(0.0), vec3(1.0));
    return mix(
        clamped * 12.92,
        1.055 * pow(clamped, vec3(1.0 / 2.4)) - 0.055,
        greaterThan(clamped, vec3(0.0031308))
    );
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
    vec3 col = max(hdrColor, vec3(0.0));

    // Gentle CAS sharpening on opaque terrain to preserve block detail after TAAU
    if (revZ > 0.0) {
        ivec2 maxPx = dims - ivec2(1);
        vec3 n = texelFetch(hdrTex, clamp(pixel + ivec2(0, -1), ivec2(0), maxPx), 0).rgb;
        vec3 s = texelFetch(hdrTex, clamp(pixel + ivec2(0,  1), ivec2(0), maxPx), 0).rgb;
        vec3 e = texelFetch(hdrTex, clamp(pixel + ivec2( 1, 0), ivec2(0), maxPx), 0).rgb;
        vec3 w = texelFetch(hdrTex, clamp(pixel + ivec2(-1, 0), ivec2(0), maxPx), 0).rgb;
        vec3 minN = min(col, min(min(n, s), min(e, w)));
        vec3 maxN = max(col, max(max(n, s), max(e, w)));
        vec3 amp = clamp(min(minN, 2.0 - maxN) / max(maxN, vec3(1e-4)), 0.0, 1.0);
        float sharpW = -0.14 * dot(amp, vec3(0.2126, 0.7152, 0.0722));
        col = max((col + (n + s + e + w) * sharpW) / max(1.0 + 4.0 * sharpW, 1e-4), vec3(0.0));
    }

    // Subtle optical lens corner falloff
    vec2 centered = uv * 2.0 - 1.0;
    float vignette = 1.0 - dot(centered, centered) * 0.065;
    col *= clamp(vignette, 0.85, 1.0);

    vec3 mapped = lumenAgxFilmic(col);
    return lumenLinearToSrgb(mapped);
}
