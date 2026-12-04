#pragma once

// VanillAA (MPL-2.0) - GLSL 460 Core Faithful Vanilla+ Sky Port
float vanillaaSkyHash(vec3 p) {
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
    if (dimId > 0.5) return vec3(0.02, 0.015, 0.036) + vec3(0.06, 0.03, 0.10) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 vanillaSky = max(u_Env.skyColorAndRain.rgb, vec3(0.02, 0.03, 0.06));
    vec3 vanillaFog = max(u_Env.fogColorAndThunder.rgb, vec3(0.04, 0.05, 0.08));
    vec3 zenith = mix(vec3(0.014, 0.020, 0.046), mix(vec3(0.32, 0.56, 0.96), vanillaSky, 0.45), dayF);
    vec3 horizon = mix(vec3(0.040, 0.056, 0.100), mix(vec3(0.68, 0.82, 0.98), vanillaFog, 0.45), dayF);
    horizon = mix(horizon, vec3(0.98, 0.48, 0.24), sunset * 0.78);

    float upF = pow(clamp(rayDir.y, 0.0, 1.0), 0.52);
    vec3 sky = mix(horizon * 0.50, mix(horizon, zenith, upF), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.75 + u_Env.fogColorAndThunder.w * 0.20, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.38, 0.42, 0.48), dayF), overcast);

    // Classic crisp vanilla-style square sun & moon
    vec3 sunRight = normalize(cross(abs(sunDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0), sunDir));
    vec3 sunOrthoUp = cross(sunDir, sunRight);
    float sunDot = dot(rayDir, sunDir);
    float squareSun = (sunDot > 0.0 ? smoothstep(0.062, 0.054, max(abs(dot(rayDir, sunRight)), abs(dot(rayDir, sunOrthoUp)))) : 0.0) * (1.0 - overcast * 0.9) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += vec3(1.0, 0.95, 0.82) * squareSun * 1.4;

    vec3 moonRight = normalize(cross(abs(moonDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0), moonDir));
    vec3 moonOrthoUp = cross(moonDir, moonRight);
    float moonDot = dot(rayDir, moonDir);
    float squareMoon = (moonDot > 0.0 ? smoothstep(0.048, 0.042, max(abs(dot(rayDir, moonRight)), abs(dot(rayDir, moonOrthoUp)))) : 0.0) * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.84, 0.88, 1.0) * squareMoon * 1.1;

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = vanillaaSkyHash(floor(rayDir * 240.0));
        if (sh > 0.9945) sky += vec3(0.90, 0.94, 1.0) * smoothstep(0.9945, 0.9995, sh) * nightF * (1.0 - overcast) * 0.85;
    }
    return clamp(sky, vec3(0.0), vec3(1.0));
}
