#pragma once

// Pixel Perfect (LGPL-3.0) - GLSL 460 Core Crisp Pixel-Friendly Sky Port
float ppSkyHash(vec3 p) {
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
    if (dimId > 0.5) return vec3(0.018, 0.015, 0.036) + vec3(0.08, 0.04, 0.14) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.012, 0.018, 0.042), vec3(0.18, 0.45, 0.92), dayF);
    vec3 horizon = mix(vec3(0.035, 0.050, 0.095), vec3(0.58, 0.78, 0.98), dayF);
    horizon = mix(horizon, vec3(1.18, 0.54, 0.24), sunset * 0.85);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.52);
    vec3 sky = mix(horizon * 0.44, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.35, 0.39, 0.45), dayF), overcast);

    // Blocky square sun & moon faithful to Pixel Perfect aesthetic
    vec3 sunUp = abs(sunDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 sunRight = normalize(cross(sunUp, sunDir));
    vec3 sunOrthoUp = cross(sunDir, sunRight);
    float sunX = abs(dot(rayDir, sunRight));
    float sunY = abs(dot(rayDir, sunOrthoUp));
    float sunDot = dot(rayDir, sunDir);
    float squareSun = (sunDot > 0.0 ? smoothstep(0.055, 0.048, max(sunX, sunY)) : 0.0) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    float mu = max(sunDot, 0.0);
    sky += mix(vec3(1.2, 0.52, 0.22), vec3(1.02, 0.96, 0.88), dayF) * (pow(mu, 16.0) * 0.24 + squareSun * 3.0);

    float moonDot = dot(rayDir, moonDir);
    vec3 moonRight = normalize(cross(abs(moonDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0), moonDir));
    vec3 moonOrthoUp = cross(moonDir, moonRight);
    float squareMoon = (moonDot > 0.0 ? smoothstep(0.044, 0.038, max(abs(dot(rayDir, moonRight)), abs(dot(rayDir, moonOrthoUp)))) : 0.0) * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.75, 0.85, 1.0) * squareMoon * 1.45;

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = ppSkyHash(floor(rayDir * 240.0));
        if (sh > 0.9945) sky += vec3(0.90, 0.94, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast);
    }
    return max(sky, vec3(0.0));
}
