#pragma once

// RenderPearl (MIT) - GLSL 460 Core Luminous Cool Sky Port
float pearlSkyHash(vec3 p) {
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.025, 0.02));
    if (dimId > 0.5) return vec3(0.020, 0.016, 0.040) + vec3(0.11, 0.05, 0.18) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.012, 0.020, 0.048), vec3(0.14, 0.44, 0.92), dayF);
    vec3 horizon = mix(vec3(0.036, 0.054, 0.102), vec3(0.54, 0.80, 0.98), dayF);
    horizon = mix(horizon, vec3(1.24, 0.55, 0.26), sunset * 0.85);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.52);
    vec3 sky = mix(horizon * 0.42, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.35, 0.40, 0.46), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float disc = smoothstep(0.9983, 0.9994, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.22, 0.52, 0.24), vec3(1.04, 0.98, 0.92), dayF) * (pow(mu, 12.0) * 0.30 + disc * 3.6);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.70, 0.86, 1.0) * (pow(muM, 28.0) * 0.18 * nightF + smoothstep(0.9985, 0.9995, muM) * nightF * 1.4);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = pearlSkyHash(floor(rayDir * 260.0));
        if (sh > 0.9945) sky += vec3(0.88, 0.95, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    return max(sky, vec3(0.0));
}
