#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// Arc Shader (GPL-3.0) - GLSL 460 Core High-Contrast Sapphire Sky, Teal Night Shimmer & Wind-Sheared Cloud Bands
float arcSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float arcNoise2(vec2 p) {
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.92, 0.24, 0.04);
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.02, 0.02));
    if (dimId > 0.5) {
        vec3 col = vec3(0.014, 0.016, 0.036) + vec3(0.06, 0.14, 0.24) * exp(-abs(rayDir.y) * 5.0);
        float sh = arcSkyHash(floor(rayDir * 270.0));
        if (sh > 0.994) col += vec3(0.75, 0.92, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.26, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.06, -0.22, sunDir.y);

    // Cinema sapphire-indigo zenith + icy silver-teal horizon + amber sunset flare
    vec3 zenith = mix(vec3(0.006, 0.014, 0.034), vec3(0.05, 0.26, 0.76), dayF);
    vec3 horizon = mix(vec3(0.018, 0.045, 0.085), vec3(0.46, 0.80, 0.92), dayF);
    zenith = mix(zenith, vec3(0.14, 0.18, 0.42), sunset * 0.60);
    horizon = mix(horizon, vec3(1.32, 0.52, 0.26), sunset * 0.86);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.55);
    vec3 sky = mix(horizon * 0.38, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.80 + u_Env.fogColorAndThunder.w * 0.20, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.03, 0.04, 0.06), vec3(0.30, 0.36, 0.44), dayF), overcast);

    // Crisp solar ring & streak flare
    float mu = max(dot(rayDir, sunDir), 0.0);
    float haloRing = exp(-abs(mu - 0.978) * 180.0) * 0.22 * (1.0 - overcast) * dayF;
    float mie = (pow(mu, 12.0) * 0.30 + pow(mu, 130.0) * 1.25) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9985, 0.9995, mu) * (1.0 - overcast * 0.94) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.30, 0.54, 0.22), vec3(1.06, 0.98, 0.92), dayF) * (mie + haloRing + disc * 4.4);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.62, 0.86, 1.0) * (pow(muM, 32.0) * 0.20 * nightF + smoothstep(0.9986, 0.9995, muM) * nightF * 1.40);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float shimmer = pow(sin(rayDir.x * 4.5 + timeSec * 0.25) * 0.5 + 0.5, 3.0) * smoothstep(0.12, 0.55, rayDir.y) * smoothstep(0.85, 0.35, rayDir.y);
        sky += vec3(0.08, 0.65, 0.72) * shimmer * nightF * (1.0 - overcast) * 0.22;
        float sh = arcSkyHash(floor(rayDir * 270.0));
        if (sh > 0.9942) sky += vec3(0.86, 0.96, 1.0) * smoothstep(0.9942, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.04, 0.20, 0.42) * skyBrightness, 0.70);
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
    // Wind-sheared high-contrast dramatic cloud bands
    float dy = 240.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 45.0, 2600.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * vec2(0.0018, 0.0046) + vec2(timeSec * 0.018, timeSec * 0.005);
    float f = arcNoise2(p) * 0.55 + arcNoise2(p * 2.4 + vec2(5.1, 2.7)) * 0.30 + arcNoise2(p * 5.0) * 0.15;
    float d = smoothstep(mix(0.48, 0.33, rainStrength), mix(0.72, 0.58, rainStrength), f);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    vec3 lit = mix(vec3(0.06, 0.12, 0.20), vec3(1.16, 1.16, 1.12), dayF);
    lit = mix(lit, vec3(1.36, 0.58, 0.28), sunset * 0.82);
    vec3 shd = mix(vec3(0.02, 0.04, 0.08), vec3(0.28, 0.40, 0.56), dayF);
    vec3 col = mix(shd, lit, smoothstep(0.45, 0.75, f));
    col += vec3(0.95, 0.90, 0.80) * pow(max(dot(rayDir, sunDir), 0.0), 10.0) * 0.42 * dayF;
    float alpha = d * mix(0.76, 0.92, rainStrength) * smoothstep(0.02, 0.14, abs(rayDir.y)) * exp(-t * 0.00038);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.93));
}
