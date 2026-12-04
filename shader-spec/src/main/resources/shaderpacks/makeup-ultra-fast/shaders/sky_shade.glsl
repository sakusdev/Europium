#pragma once

// MakeUp - Ultra Fast (LGPL-3.0-or-later) - GLSL 460 Core Sky Port
float makeupSkyHash(vec3 p) {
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
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.012, 0.020, 0.048), vec3(0.15, 0.42, 0.90), dayF);
    vec3 horizon = mix(vec3(0.036, 0.052, 0.105), vec3(0.56, 0.78, 0.98), dayF);
    zenith = mix(zenith, vec3(0.22, 0.24, 0.46), sunset * 0.60);
    horizon = mix(horizon, vec3(1.28, 0.54, 0.24), sunset * 0.85);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.52);
    vec3 sky = mix(horizon * 0.42, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.35, 0.39, 0.45), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 12.0) * 0.30 + pow(mu, 110.0) * 1.05) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9982, 0.9994, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.22, 0.52, 0.22), vec3(1.02, 0.97, 0.90), dayF) * (mie + disc * 3.8);

    float muM = max(dot(rayDir, moonDir), 0.0);
    float mDisc = smoothstep(0.9985, 0.9995, muM) * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.68, 0.80, 1.0) * (pow(muM, 30.0) * 0.16 * nightF + mDisc * 1.35);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = makeupSkyHash(floor(rayDir * 260.0));
        if (sh > 0.9945) {
            float twinkle = 0.7 + 0.3 * sin(timeSec * 2.2 + sh * 80.0);
            sky += vec3(0.88, 0.92, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast) * twinkle;
        }
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.05, 0.18, 0.38) * skyBrightness, 0.70);
    return max(sky, vec3(0.0));
}
