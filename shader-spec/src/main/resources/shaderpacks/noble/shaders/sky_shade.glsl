#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// Noble Shaders (GPL-3.0) - GLSL 460 Core High-Contrast Physical Rayleigh/Mie Sky + Sculpted Clouds
float nobleSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float nobleNoise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = fract(sin(dot(i, vec2(127.1, 311.7))) * 43758.5453);
    float b = fract(sin(dot(i + vec2(1.0, 0.0), vec2(127.1, 311.7))) * 43758.5453);
    float c = fract(sin(dot(i + vec2(0.0, 1.0), vec2(127.1, 311.7))) * 43758.5453);
    float d = fract(sin(dot(i + vec2(1.0, 1.0), vec2(127.1, 311.7))) * 43758.5453);
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float nobleFbm(vec2 p) {
    float v = 0.0;
    float a = 0.5;
    for (int i = 0; i < 4; i++) {
        v += a * nobleNoise2(p);
        p = p * 2.07 + vec2(9.2, 5.4);
        a *= 0.48;
    }
    return v;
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.90, 0.22, 0.04);
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.08, 0.018, 0.014));
    if (dimId > 0.5) {
        vec3 col = vec3(0.015, 0.012, 0.032) + vec3(0.10, 0.04, 0.18) * exp(-abs(rayDir.y) * 5.5);
        float sh = nobleSkyHash(floor(rayDir * 280.0));
        if (sh > 0.994) col += vec3(0.85, 0.80, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.26, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 7.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.06, -0.22, sunDir.y);

    // Physical deep cobalt zenith + cool pale horizon + pink-magenta Belt of Venus twilight
    vec3 zenith = mix(vec3(0.006, 0.010, 0.028), vec3(0.04, 0.20, 0.72), dayF);
    vec3 horizon = mix(vec3(0.022, 0.034, 0.078), vec3(0.44, 0.66, 0.94), dayF);
    zenith = mix(zenith, vec3(0.14, 0.12, 0.34), sunset * 0.70);
    float antiSun = smoothstep(-0.2, 0.6, -dot(rayDir, sunDir));
    vec3 twiHor = mix(vec3(1.40, 0.44, 0.18), vec3(0.75, 0.34, 0.62), antiSun * 0.75);
    horizon = mix(horizon, twiHor, sunset * 0.92);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.60);
    vec3 sky = mix(horizon * 0.32, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.82 + u_Env.fogColorAndThunder.w * 0.18, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.028, 0.032, 0.046), vec3(0.26, 0.30, 0.36), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 16.0) * 0.35 + pow(mu, 180.0) * 1.65) * (1.0 - overcast * 0.90);
    float disc = smoothstep(0.9986, 0.9995, mu) * (1.0 - overcast * 0.95) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.38, 0.48, 0.18), vec3(1.08, 0.98, 0.88), dayF) * (mie + disc * 4.8);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.65, 0.78, 1.0) * (pow(muM, 36.0) * 0.18 * nightF + smoothstep(0.9986, 0.9995, muM) * nightF * 1.45);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = nobleSkyHash(floor(rayDir * 290.0));
        if (sh > 0.9945) sky += vec3(0.92, 0.95, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.04, 0.16, 0.36) * skyBrightness, 0.72);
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
    // High-contrast dramatic sculpted cumulus + crisp high cirrus streaks
    float dy = 235.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.015) || (dy < -4.0 && rayDir.y < -0.015))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 50.0, 2600.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * 0.0022 + vec2(timeSec * 0.010, timeSec * 0.003);
    float warp = nobleFbm(p * 0.7) * 0.45;
    float f = nobleFbm(p + vec2(warp, -warp));
    float d = smoothstep(mix(0.46, 0.32, rainStrength), mix(0.70, 0.58, rainStrength), f);
    float fSun = nobleFbm(p + vec2(warp, -warp) + sunDir.xz * 0.12);
    float shadow = clamp(1.0 - max(fSun - f, 0.0) * 5.2, 0.18, 1.0);

    float dayF = smoothstep(-0.08, 0.26, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    vec3 lit = mix(vec3(0.05, 0.08, 0.16), vec3(1.16, 1.10, 1.00), dayF);
    lit = mix(lit, vec3(1.45, 0.50, 0.22), sunset * 0.85);
    vec3 dark = mix(vec3(0.018, 0.025, 0.055), vec3(0.22, 0.30, 0.48), dayF);
    vec3 col = mix(dark, lit, shadow);
    col += vec3(1.0, 0.82, 0.62) * pow(max(dot(rayDir, sunDir), 0.0), 12.0) * 0.50 * dayF * (1.0 - rainStrength * 0.75);
    float alpha = d * mix(0.86, 0.95, rainStrength) * smoothstep(0.015, 0.14, abs(rayDir.y)) * exp(-t * 0.00036);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.95));
}
