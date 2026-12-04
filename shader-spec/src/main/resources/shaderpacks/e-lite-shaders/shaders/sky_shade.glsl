#pragma once

// E-LITE Shaders (LGPL-3.0-or-later, MakeUp edit) - GLSL 460 Core Luminous Sky Port
float eliteSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.92, 0.24, 0.05);
    if (dimId < -0.5) {
        vec3 f = max(u_Env.fogColorAndThunder.rgb, vec3(0.11, 0.025, 0.02));
        return mix(f * 0.45, f * 1.25, clamp(rayDir.y * 0.5 + 0.5, 0.0, 1.0));
    }
    if (dimId > 0.5) {
        vec3 col = vec3(0.020, 0.015, 0.040) + vec3(0.12, 0.05, 0.20) * exp(-abs(rayDir.y) * 5.0);
        float sh = eliteSkyHash(floor(rayDir * 250.0));
        if (sh > 0.9935) col += vec3(0.85, 0.72, 1.0) * smoothstep(0.9935, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.2) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.014, 0.020, 0.050), vec3(0.16, 0.44, 0.94), dayF);
    vec3 horizon = mix(vec3(0.040, 0.055, 0.110), vec3(0.60, 0.80, 1.00), dayF);
    zenith = mix(zenith, vec3(0.24, 0.22, 0.48), sunset * 0.65);
    horizon = mix(horizon, vec3(1.38, 0.58, 0.26), sunset * 0.88);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.50);
    vec3 sky = mix(horizon * 0.42, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.76 + u_Env.fogColorAndThunder.w * 0.24, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.36, 0.40, 0.46), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 10.0) * 0.34 + pow(mu, 96.0) * 1.15) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9982, 0.9993, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.30, 0.56, 0.22), vec3(1.06, 0.98, 0.90), dayF) * (mie + disc * 4.2);

    float muM = max(dot(rayDir, moonDir), 0.0);
    float mDisc = smoothstep(0.9985, 0.9995, muM) * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.70, 0.84, 1.0) * (pow(muM, 28.0) * 0.18 * nightF + mDisc * 1.45);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = eliteSkyHash(floor(rayDir * 265.0));
        if (sh > 0.9945) {
            sky += vec3(0.90, 0.94, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast) * 1.1;
        }
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.05, 0.20, 0.42) * skyBrightness, 0.70);
    return max(sky, vec3(0.0));
}
