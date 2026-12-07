#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// Miniature Shader (Apache-2.0) - GLSL 460 Core Bright Toy-Diorama Azure Sky & Rounded Puffy Cartoon Clouds
float miniSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float miniNoise2(vec2 p) {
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.025, 0.02));
    if (dimId > 0.5) return vec3(0.020, 0.015, 0.038) + vec3(0.09, 0.05, 0.16) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // Cheerful saturated turquoise-cerulean toy-box sky
    vec3 zenith = mix(vec3(0.012, 0.020, 0.050), vec3(0.08, 0.54, 0.98), dayF);
    vec3 horizon = mix(vec3(0.035, 0.058, 0.115), vec3(0.46, 0.92, 0.95), dayF);
    horizon = mix(horizon, vec3(1.24, 0.60, 0.28), sunset * 0.82);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.48);
    vec3 sky = mix(horizon * 0.45, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.35, 0.42, 0.48), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float disc = smoothstep(0.9978, 0.9990, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.25, 0.62, 0.26), vec3(1.06, 0.98, 0.84), dayF) * (pow(mu, 10.0) * 0.24 + disc * 3.8);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.75, 0.88, 1.0) * smoothstep(0.9984, 0.9994, muM) * nightF * 1.45;

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = miniSkyHash(floor(rayDir * 240.0));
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
    // Distinct rounded toy-diorama puffy clouds with clean sharp edges
    float dy = 185.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 35.0, 2000.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * 0.0040 + vec2(timeSec * 0.014, 0.0);
    float n = miniNoise2(p) * 0.7 + miniNoise2(p * 2.0 + 3.5) * 0.3;
    float d = smoothstep(mix(0.50, 0.36, rainStrength), mix(0.60, 0.48, rainStrength), n);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    vec3 top = mix(vec3(0.10, 0.15, 0.28), vec3(1.14, 1.15, 1.16), dayF);
    top = mix(top, vec3(1.30, 0.68, 0.36), sunset * 0.78);
    vec3 rim = mix(vec3(0.04, 0.06, 0.14), vec3(0.64, 0.82, 0.96), dayF);
    vec3 col = mix(rim, top, smoothstep(0.50, 0.72, n));
    float alpha = d * mix(0.86, 0.94, rainStrength) * smoothstep(0.02, 0.14, abs(rayDir.y)) * exp(-t * 0.00048);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.94));
}
