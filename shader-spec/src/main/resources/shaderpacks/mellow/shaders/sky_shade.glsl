#pragma once

// Mellow Shader (MIT) - GLSL 460 Core Soft Pastel Sky Port
float mellowSkyHash(vec3 p) {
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.82, 0.24, 0.05);
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.03, 0.025));
    if (dimId > 0.5) {
        vec3 col = vec3(0.022, 0.018, 0.038) + vec3(0.08, 0.05, 0.13) * exp(-abs(rayDir.y) * 5.0);
        float sh = mellowSkyHash(floor(rayDir * 240.0));
        if (sh > 0.994) col += vec3(0.85, 0.80, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.015, 0.022, 0.048), vec3(0.22, 0.48, 0.88), dayF);
    vec3 horizon = mix(vec3(0.042, 0.056, 0.095), vec3(0.68, 0.82, 0.96), dayF);
    zenith = mix(zenith, vec3(0.26, 0.25, 0.44), sunset * 0.55);
    horizon = mix(horizon, vec3(1.18, 0.62, 0.34), sunset * 0.85);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.50);
    vec3 sky = mix(horizon * 0.45, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.75 + u_Env.fogColorAndThunder.w * 0.25, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.045, 0.055, 0.072), vec3(0.38, 0.42, 0.48), dayF), overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 10.0) * 0.28 + pow(mu, 80.0) * 0.85) * (1.0 - overcast * 0.85);
    float disc = smoothstep(0.9980, 0.9993, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.18, 0.60, 0.28), vec3(1.04, 0.98, 0.90), dayF) * (mie + disc * 3.2);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.72, 0.82, 0.98) * (pow(muM, 26.0) * 0.16 * nightF + smoothstep(0.9984, 0.9994, muM) * nightF * 1.25);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = mellowSkyHash(floor(rayDir * 250.0));
        if (sh > 0.9945) sky += vec3(0.92, 0.94, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.06, 0.22, 0.40) * skyBrightness, 0.68);
    return max(sky, vec3(0.0));
}
