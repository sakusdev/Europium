#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// CTR VCR (MIT) - GLSL 460 Core Nostalgic Analog VHS / CRT Sky, Warm Haze & Scanline Shimmer
float ctrSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float ctrNoise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = fract(sin(dot(i, vec2(127.1, 311.7))) * 43758.5453);
    float b = fract(sin(dot(i + vec2(1.0, 0.0), vec2(127.1, 311.7))) * 43758.5453);
    float c = fract(sin(dot(i + vec2(0.0, 1.0), vec2(127.1, 311.7))) * 43758.5453);
    float d = fract(sin(dot(i + vec2(1.0, 1.0), vec2(127.1, 311.7))) * 43758.5453);
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

vec3 irisPackShadeSky(
    vec3 rayDir,
    vec3 sunDir,
    vec3 moonDir,
    float skyBrightness,
    float rainStrength,
    float timeSec,
    vec3 camWorldPos
) {
    float dimId = u_Env.eyeAndDimension.w;
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.028, 0.02));
    if (dimId > 0.5) return vec3(0.022, 0.018, 0.036) + vec3(0.08, 0.05, 0.12) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // Vintage 1990s camcorder slightly desaturated teal-sepia sky + analog scanlines
    vec3 zenith = mix(vec3(0.018, 0.022, 0.044), vec3(0.18, 0.38, 0.68), dayF);
    vec3 horizon = mix(vec3(0.045, 0.052, 0.082), vec3(0.68, 0.74, 0.72), dayF);
    horizon = mix(horizon, vec3(1.10, 0.54, 0.30), sunset * 0.85);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.55);
    vec3 sky = mix(horizon * 0.45, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.06), vec3(0.32, 0.35, 0.38), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float disc = smoothstep(0.9980, 0.9993, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += vec3(1.15, 0.82, 0.56) * (pow(mu, 10.0) * 0.25 + disc * 3.0);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.75, 0.80, 0.88) * smoothstep(0.9984, 0.9994, muM) * nightF * 1.25;

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = ctrSkyHash(floor(rayDir * 220.0));
        if (sh > 0.9945) sky += vec3(0.88, 0.86, 0.82) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    // Subtle analog CRT horizon scanline ripple
    float scan = 0.96 + 0.04 * sin(rayDir.y * 220.0 + timeSec * 12.0);
    return max(sky * scan, vec3(0.0));
}

vec4 irisPackShadeClouds(
    vec3 rayDir,
    vec3 sunDir,
    vec3 moonDir,
    float skyBrightness,
    float rainStrength,
    float timeSec,
    vec3 camWorldPos
) {
    // Soft low-contrast vintage VHS cloud wash
    float dy = 195.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 40.0, 2100.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * 0.0030 + vec2(timeSec * 0.012, 0.0);
    float f = ctrNoise2(p) * 0.65 + ctrNoise2(p * 2.1) * 0.35;
    float d = smoothstep(mix(0.47, 0.33, rainStrength), mix(0.76, 0.60, rainStrength), f);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    vec3 col = mix(vec3(0.07, 0.08, 0.12), vec3(0.92, 0.90, 0.84), dayF);
    col = mix(col, vec3(1.12, 0.62, 0.38), sunset * 0.78);
    float alpha = d * mix(0.68, 0.86, rainStrength) * smoothstep(0.02, 0.16, abs(rayDir.y)) * exp(-t * 0.00045);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.88));
}
