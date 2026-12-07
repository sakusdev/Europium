#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// Mellow Shader (MIT) - GLSL 460 Core Dreamy Pastel Lavender-Peach Sky & Cotton-Candy Clouds
float mellowSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float mellowNoise2(vec2 p) {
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
    float fluid = u_Env.eyeAndDimension.z;
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.82, 0.24, 0.05);
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.03, 0.025));
    if (dimId > 0.5) {
        vec3 col = vec3(0.024, 0.018, 0.042) + vec3(0.12, 0.07, 0.18) * exp(-abs(rayDir.y) * 5.0);
        float sh = mellowSkyHash(floor(rayDir * 240.0));
        if (sh > 0.994) col += vec3(0.95, 0.85, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 5.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // Mellow pastel periwinkle-lavender zenith + warm peach-rose horizon
    vec3 zenith = mix(vec3(0.022, 0.020, 0.058), vec3(0.32, 0.44, 0.86), dayF);
    vec3 horizon = mix(vec3(0.060, 0.052, 0.105), vec3(0.92, 0.80, 0.82), dayF);
    zenith = mix(zenith, vec3(0.36, 0.26, 0.56), sunset * 0.65);
    horizon = mix(horizon, vec3(1.26, 0.68, 0.52), sunset * 0.88);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.50);
    vec3 sky = mix(horizon * 0.48, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.75 + u_Env.fogColorAndThunder.w * 0.25, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.055, 0.055, 0.082), vec3(0.42, 0.44, 0.52), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 8.0) * 0.30 + pow(mu, 70.0) * 0.85) * (1.0 - overcast * 0.85);
    float disc = smoothstep(0.9978, 0.9992, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.24, 0.68, 0.44), vec3(1.06, 0.96, 0.86), dayF) * (mie + disc * 3.4);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.84, 0.78, 1.0) * (pow(muM, 24.0) * 0.18 * nightF + smoothstep(0.9984, 0.9994, muM) * nightF * 1.30);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = mellowSkyHash(floor(rayDir * 245.0));
        if (sh > 0.9942) sky += vec3(0.98, 0.92, 1.0) * smoothstep(0.9942, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.06, 0.22, 0.40) * skyBrightness, 0.68);
    return max(sky, vec3(0.0));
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
    // Soft puffy pastel cotton-candy clouds with rosy-gold rim highlights
    float dy = 200.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 40.0, 2200.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * 0.0029 + vec2(timeSec * 0.011, -timeSec * 0.004);
    float f = mellowNoise2(p) * 0.55 + mellowNoise2(p * 2.1 + 3.1) * 0.30 + mellowNoise2(p * 4.3 + 8.9) * 0.15;
    float d = smoothstep(mix(0.46, 0.32, rainStrength), mix(0.76, 0.60, rainStrength), f);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 5.8) * (1.0 - rainStrength * 0.85);
    vec3 topCol = mix(vec3(0.10, 0.09, 0.20), vec3(1.12, 1.02, 1.00), dayF);
    topCol = mix(topCol, vec3(1.28, 0.72, 0.58), sunset * 0.82);
    vec3 baseCol = mix(vec3(0.05, 0.04, 0.12), vec3(0.66, 0.62, 0.80), dayF);
    vec3 col = mix(baseCol, topCol, smoothstep(0.45, 0.75, f));
    col += vec3(1.0, 0.78, 0.68) * pow(max(dot(rayDir, sunDir), 0.0), 6.0) * 0.28 * dayF;
    float alpha = d * mix(0.72, 0.88, rainStrength) * smoothstep(0.02, 0.16, abs(rayDir.y)) * exp(-t * 0.00045);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.90));
}
