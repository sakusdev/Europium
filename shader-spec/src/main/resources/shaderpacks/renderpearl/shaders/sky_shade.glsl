#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// RenderPearl (LGPL-3.0-or-later) - GLSL 460 Core Pearlescent Iridescent Sky, Rainbow Corona & Silky Clouds
float pearlSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float pearlNoise2(vec2 p) {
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.11, 0.025, 0.04));
    if (dimId > 0.5) return vec3(0.022, 0.015, 0.045) + vec3(0.16, 0.06, 0.22) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // Opalescent violet-sapphire zenith + rose-aqua mother-of-pearl horizon
    vec3 zenith = mix(vec3(0.016, 0.014, 0.052), vec3(0.24, 0.34, 0.88), dayF);
    float pearlHue = sin(atan(rayDir.x, -rayDir.z) * 2.0 + timeSec * 0.15) * 0.5 + 0.5;
    vec3 pearlHor = mix(vec3(0.68, 0.84, 0.98), vec3(0.86, 0.72, 0.96), pearlHue);
    vec3 horizon = mix(vec3(0.045, 0.040, 0.105), pearlHor, dayF);
    horizon = mix(horizon, vec3(1.26, 0.52, 0.62), sunset * 0.84);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.50);
    vec3 sky = mix(horizon * 0.44, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.045, 0.048, 0.072), vec3(0.36, 0.40, 0.50), dayF), overcast);

    // Iridescent solar corona ring
    float mu = max(dot(rayDir, sunDir), 0.0);
    float ring1 = exp(-abs(mu - 0.965) * 140.0) * dayF * (1.0 - overcast);
    float ring2 = exp(-abs(mu - 0.955) * 160.0) * dayF * (1.0 - overcast);
    sky += vec3(0.95, 0.55, 0.95) * ring1 * 0.26 + vec3(0.45, 0.95, 0.88) * ring2 * 0.22;

    float mie = (pow(mu, 10.0) * 0.26 + pow(mu, 95.0) * 1.00) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9983, 0.9994, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.28, 0.56, 0.52), vec3(1.06, 0.98, 1.02), dayF) * (mie + disc * 4.0);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.80, 0.78, 1.0) * (pow(muM, 28.0) * 0.20 * nightF + smoothstep(0.9985, 0.9995, muM) * nightF * 1.45);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = pearlSkyHash(floor(rayDir * 265.0));
        if (sh > 0.9940) sky += vec3(0.92, 0.90, 1.0) * smoothstep(0.9940, 0.9995, sh) * nightF * (1.0 - overcast);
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
    // Silky opalescent clouds with violet shadows and rose-gold highlights
    float dy = 212.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 40.0, 2200.0);
    vec2 p = (camWorldPos.xz + rayDir.xz * t) * 0.0028 + vec2(timeSec * 0.012, timeSec * 0.005);
    float f = pearlNoise2(p) * 0.6 + pearlNoise2(p * 2.2 + 4.1) * 0.28 + pearlNoise2(p * 4.5 + 1.3) * 0.12;
    float d = smoothstep(mix(0.47, 0.32, rainStrength), mix(0.75, 0.58, rainStrength), f);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    vec3 lit = mix(vec3(0.10, 0.09, 0.22), vec3(1.12, 1.04, 1.14), dayF);
    lit = mix(lit, vec3(1.30, 0.66, 0.72), sunset * 0.80);
    vec3 shd = mix(vec3(0.05, 0.04, 0.14), vec3(0.48, 0.44, 0.76), dayF);
    vec3 col = mix(shd, lit, smoothstep(0.45, 0.75, f));
    float alpha = d * mix(0.76, 0.90, rainStrength) * smoothstep(0.02, 0.16, abs(rayDir.y)) * exp(-t * 0.00042);
    return vec4(max(col, vec3(0.0)), clamp(alpha, 0.0, 0.92));
}
