#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// MakeUp - Ultra Fast (LGPL-3.0-or-later) - GLSL 460 Core Vibrant Stylized Sky & Crisp Layered Clouds
float makeupSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float makeupNoise2(vec2 p) {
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.86, 0.22, 0.04);
    if (dimId < -0.5) {
        vec3 fog = max(u_Env.fogColorAndThunder.rgb, vec3(0.09, 0.02, 0.02));
        return mix(fog * 0.45, fog * 1.15, clamp(rayDir.y * 0.5 + 0.5, 0.0, 1.0));
    }
    if (dimId > 0.5) {
        vec3 col = vec3(0.018, 0.014, 0.035) + vec3(0.09, 0.04, 0.14) * exp(-abs(rayDir.y) * 5.0);
        float sh = makeupSkyHash(floor(rayDir * 240.0));
        if (sh > 0.994) col += vec3(0.80, 0.72, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // MakeUp vibrant electric cyan-cerulean day + golden sunset
    vec3 zenith = mix(vec3(0.010, 0.022, 0.055), vec3(0.06, 0.48, 0.96), dayF);
    vec3 horizon = mix(vec3(0.032, 0.062, 0.125), vec3(0.52, 0.88, 1.00), dayF);
    zenith = mix(zenith, vec3(0.24, 0.26, 0.54), sunset * 0.60);
    horizon = mix(horizon, vec3(1.36, 0.64, 0.26), sunset * 0.86);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.46);
    vec3 sky = mix(horizon * 0.44, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.35, 0.41, 0.48), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 10.0) * 0.34 + pow(mu, 110.0) * 1.15) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9980, 0.9993, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.26, 0.56, 0.24), vec3(1.06, 0.98, 0.88), dayF) * (mie + disc * 4.2);

    float muM = max(dot(rayDir, moonDir), 0.0);
    float mDisc = smoothstep(0.9985, 0.9995, muM) * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.68, 0.82, 1.0) * (pow(muM, 30.0) * 0.18 * nightF + mDisc * 1.40);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = makeupSkyHash(floor(rayDir * 255.0));
        if (sh > 0.9935) {
            float twinkle = 0.7 + 0.3 * sin(timeSec * 2.5 + sh * 80.0);
            sky += vec3(0.88, 0.94, 1.0) * smoothstep(0.9935, 0.9995, sh) * nightF * (1.0 - overcast) * twinkle;
        }
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.05, 0.20, 0.42) * skyBrightness, 0.70);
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
    // Crisp fast 2-octave stylized puffy MakeUp clouds with warm sunlit rims
    float dy = 205.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 40.0, 2200.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * 0.0032 + vec2(timeSec * 0.015, timeSec * 0.006);
    float n = makeupNoise2(p) * 0.65 + makeupNoise2(p * 2.15 + 4.7) * 0.35;
    float d = smoothstep(mix(0.49, 0.34, rainStrength), mix(0.68, 0.56, rainStrength), n);
    float nSun = makeupNoise2(p + sunDir.xz * 0.07) * 0.65 + makeupNoise2((p + sunDir.xz * 0.07) * 2.15 + 4.7) * 0.35;
    float rim = clamp(1.0 - max(nSun - n, 0.0) * 3.8, 0.42, 1.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    vec3 brightCol = mix(vec3(0.08, 0.12, 0.22), vec3(1.16, 1.14, 1.08), dayF);
    brightCol = mix(brightCol, vec3(1.36, 0.68, 0.34), sunset * 0.80);
    vec3 shadeCol = mix(vec3(0.03, 0.05, 0.10), vec3(0.46, 0.60, 0.84), dayF);
    vec3 col = mix(shadeCol, brightCol, rim);
    float sunGlow = pow(max(dot(rayDir, sunDir), 0.0), 8.0) * 0.32 * dayF * (1.0 - rainStrength * 0.7);
    col += vec3(1.0, 0.88, 0.68) * sunGlow;
    float alpha = d * mix(0.84, 0.94, rainStrength) * smoothstep(0.02, 0.15, abs(rayDir.y)) * exp(-t * 0.00042);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.95));
}
