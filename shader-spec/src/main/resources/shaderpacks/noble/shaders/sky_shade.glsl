#pragma once

// Noble Shaders (GPL-3.0) - GLSL 460 Core High-Contrast Physical Rayleigh/Mie Sky Port
float nobleSkyHash(vec3 p) {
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.90, 0.22, 0.04);
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.08, 0.018, 0.014));
    if (dimId > 0.5) {
        vec3 col = vec3(0.015, 0.012, 0.032) + vec3(0.10, 0.04, 0.18) * exp(-abs(rayDir.y) * 5.5);
        float sh = nobleSkyHash(floor(rayDir * 280.0));
        if (sh > 0.994) col += vec3(0.85, 0.80, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.26, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 7.2) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.06, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.008, 0.013, 0.032), vec3(0.09, 0.28, 0.78), dayF);
    vec3 horizon = mix(vec3(0.025, 0.038, 0.082), vec3(0.46, 0.68, 0.95), dayF);
    zenith = mix(zenith, vec3(0.16, 0.16, 0.36), sunset * 0.65);
    horizon = mix(horizon, vec3(1.35, 0.45, 0.18), sunset * 0.90);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.58);
    vec3 sky = mix(horizon * 0.35, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.82 + u_Env.fogColorAndThunder.w * 0.18, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.03, 0.035, 0.05), vec3(0.28, 0.32, 0.38), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 14.0) * 0.32 + pow(mu, 160.0) * 1.45) * (1.0 - overcast * 0.90);
    float disc = smoothstep(0.9985, 0.9995, mu) * (1.0 - overcast * 0.95) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.35, 0.48, 0.18), vec3(1.06, 0.98, 0.88), dayF) * (mie + disc * 4.5);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.65, 0.78, 1.0) * (pow(muM, 36.0) * 0.18 * nightF + smoothstep(0.9986, 0.9995, muM) * nightF * 1.4);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = nobleSkyHash(floor(rayDir * 290.0));
        if (sh > 0.9945) sky += vec3(0.92, 0.95, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.04, 0.16, 0.36) * skyBrightness, 0.72);
    return max(sky, vec3(0.0));
}
