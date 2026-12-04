#pragma once

// Arc Shader (MIT) - GLSL 460 Core Sky Port
float arcSkyHash(vec3 p) {
    p = fract(p * vec3(443.897, 397.297, 491.187));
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
    if (fluid > 1.5 && fluid < 2.5) return vec3(0.85, 0.22, 0.04);
    if (dimId < -0.5) {
        vec3 fog = max(u_Env.fogColorAndThunder.rgb, vec3(0.09, 0.02, 0.015));
        return mix(fog * 0.42, fog * 1.18, clamp(rayDir.y * 0.5 + 0.5, 0.0, 1.0));
    }
    if (dimId > 0.5) {
        float h = exp(-abs(rayDir.y) * 5.5);
        vec3 col = vec3(0.018, 0.014, 0.032) + vec3(0.11, 0.06, 0.18) * h;
        float sh = arcSkyHash(floor(rayDir * 250.0));
        if (sh > 0.994) col += vec3(0.75, 0.72, 1.0) * smoothstep(0.994, 0.999, sh);
        return col;
    }

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 7.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.06, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.010, 0.015, 0.036), vec3(0.11, 0.34, 0.82), dayF);
    vec3 horizon = mix(vec3(0.028, 0.042, 0.088), vec3(0.52, 0.72, 0.96), dayF);
    zenith = mix(zenith, vec3(0.18, 0.19, 0.38), sunset * 0.65);
    horizon = mix(horizon, vec3(1.25, 0.52, 0.24), sunset * 0.85);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.56);
    vec3 sky = mix(horizon * 0.38, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.8 + u_Env.fogColorAndThunder.w * 0.2, 0.0, 0.95);
    vec3 rainTint = mix(vec3(0.035, 0.042, 0.062), vec3(0.32, 0.36, 0.42), dayF);
    sky = mix(sky, rainTint, overcast);

    float mu = max(dot(rayDir, sunDir), 0.0);
    float mie = (pow(mu, 14.0) * 0.30 + pow(mu, 140.0) * 1.15) * (1.0 - overcast * 0.88);
    float disc = smoothstep(0.9984, 0.9994, mu) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.2, 0.5, 0.22), vec3(1.0, 0.96, 0.88), dayF) * (mie + disc * 3.8);

    float muM = max(dot(rayDir, moonDir), 0.0);
    float mDisc = smoothstep(0.9985, 0.9995, muM) * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.68, 0.80, 1.0) * (pow(muM, 36.0) * 0.16 * nightF + mDisc * 1.35);

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = arcSkyHash(floor(rayDir * 270.0));
        if (sh > 0.995) {
            sky += vec3(0.85, 0.92, 1.0) * smoothstep(0.995, 0.9995, sh) * nightF * (1.0 - overcast) * 0.95;
        }
    }
    if (fluid > 0.5 && fluid < 1.5) sky = mix(sky, vec3(0.04, 0.16, 0.35) * skyBrightness, 0.72);
    return max(sky, vec3(0.0));
}
