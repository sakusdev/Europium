#pragma once

// CTR VCR (Apache-2.0) - GLSL 460 Core Nostalgic CRT Sky Port
float crtSkyHash(vec3 p) {
    p = fract(p * vec3(413.21, 379.13, 471.71));
    p += dot(p.zxy, p.yxz + 17.31);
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.025, 0.02)) * 0.9;
    if (dimId > 0.5) return vec3(0.02, 0.015, 0.04) + vec3(0.06, 0.03, 0.10) * exp(-abs(rayDir.y) * 4.5);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.06, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.02, 0.02, 0.05), vec3(0.24, 0.44, 0.78), dayF);
    vec3 horizon = mix(vec3(0.05, 0.06, 0.10), vec3(0.58, 0.72, 0.86), dayF);
    horizon = mix(horizon, vec3(0.95, 0.48, 0.30), sunset * 0.78);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.5);
    vec3 sky = mix(horizon * 0.45, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    sky = mix(sky, vec3(0.32, 0.34, 0.38) * (0.2 + 0.8 * dayF), clamp(rainStrength * 0.85, 0.0, 0.92));

    float mu = max(dot(rayDir, sunDir), 0.0);
    float disc = smoothstep(0.9980, 0.9992, mu) * (1.0 - rainStrength * 0.9) * smoothstep(-0.10, 0.05, sunDir.y);
    sky += vec3(1.0, 0.90, 0.72) * (pow(mu, 18.0) * 0.25 + disc * 1.45);

    float muM = max(dot(rayDir, moonDir), 0.0);
    sky += vec3(0.75, 0.82, 0.95) * smoothstep(0.9983, 0.9993, muM) * nightF * (1.0 - rainStrength * 0.9);

    if (nightF > 0.05 && rayDir.y > 0.02) {
        float sh = crtSkyHash(floor(rayDir * 190.0));
        if (sh > 0.994) sky += vec3(0.85, 0.88, 0.95) * nightF * 0.75;
    }
    return clamp(sky, vec3(0.0), vec3(1.0));
}
