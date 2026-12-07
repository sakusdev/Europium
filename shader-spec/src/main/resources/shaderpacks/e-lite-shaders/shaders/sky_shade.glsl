#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// E-LITE Shaders (Apache-2.0) - GLSL 460 Core Clean Luminous Glacial Azure Sky & Airy High Veil Clouds
float eliteSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float eliteNoise2(vec2 p) {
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.11, 0.03, 0.02));
    if (dimId > 0.5) return vec3(0.020, 0.018, 0.042) + vec3(0.10, 0.06, 0.18) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // Bright icy sky-blue zenith + crisp white-cyan horizon
    vec3 zenith = mix(vec3(0.014, 0.022, 0.052), vec3(0.16, 0.52, 0.96), dayF);
    vec3 horizon = mix(vec3(0.042, 0.062, 0.115), vec3(0.76, 0.92, 1.00), dayF);
    horizon = mix(horizon, vec3(1.26, 0.64, 0.34), sunset * 0.80);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.46);
    vec3 sky = mix(horizon * 0.46, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.045, 0.055, 0.075), vec3(0.40, 0.46, 0.54), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 10.0) * 0.26 + pow(mu, 95.0) * 1.15) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9983, 0.9994, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.24, 0.62, 0.32), vec3(1.06, 1.02, 0.96), dayF) * (mie + disc * 4.2);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.74, 0.88, 1.0) * (pow(muM, 30.0) * 0.18 * nightF + smoothstep(0.9985, 0.9995, muM) * nightF * 1.4);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = eliteSkyHash(floor(rayDir * 260.0));
        if (sh > 0.9942) sky += vec3(0.92, 0.96, 1.0) * smoothstep(0.9942, 0.9995, sh) * nightF * (1.0 - overcast);
    }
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
    // Airy high-altitude translucent cirrus veils leaving plenty of luminous azure sky
    float dy = 310.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.025) || (dy < -4.0 && rayDir.y < -0.025))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 60.0, 2800.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * vec2(0.0020, 0.0052) + vec2(timeSec * 0.014, 0.0);
    float f = eliteNoise2(p) * 0.6 + eliteNoise2(p * 2.5 + 6.3) * 0.4;
    float d = smoothstep(mix(0.56, 0.38, rainStrength), mix(0.84, 0.66, rainStrength), f);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    vec3 col = mix(vec3(0.12, 0.18, 0.30), vec3(1.12, 1.14, 1.18), dayF);
    col = mix(col, vec3(1.30, 0.72, 0.44), sunset * 0.75);
    float alpha = d * mix(0.52, 0.82, rainStrength) * smoothstep(0.025, 0.18, abs(rayDir.y)) * exp(-t * 0.00035);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.85));
}
