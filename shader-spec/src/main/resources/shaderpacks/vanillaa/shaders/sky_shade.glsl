#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// VanillAA (MIT) - GLSL 460 Core Biome-Faithful Vanilla Sky & Clean Blocky Clouds
float vanillaaSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float vanillaaHash21(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.09, 0.02, 0.015));
    if (dimId > 0.5) return vec3(0.016, 0.012, 0.028);

    float dayF = smoothstep(-0.08, 0.25, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    // Direct biome-faithful Vanilla sky dome from u_Env.skyColorAndRain.rgb
    vec3 vanillaBase = max(u_Env.skyColorAndRain.rgb, vec3(0.10, 0.16, 0.30));
    vec3 fogBase = max(u_Env.fogColorAndThunder.rgb, vec3(0.18, 0.26, 0.42));
    vec3 horizon = mix(fogBase, vec3(1.12, 0.48, 0.22), sunset * 0.72);
    vec3 sky = mix(horizon * 0.45, mix(horizon, vanillaBase * 1.15, pow(clamp(rayDir.y, 0.0, 1.0), 0.55)), smoothstep(-0.35, 0.02, rayDir.y));

    float overcast = clamp(rainStrength * 0.75 + u_Env.fogColorAndThunder.w * 0.25, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.06), vec3(0.32, 0.36, 0.42), dayF), overcast);

    // Vanilla square sun & moon
    vec3 sunUp = abs(sunDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 sunRight = normalize(cross(sunUp, sunDir));
    vec3 sunOrthoUp = cross(sunDir, sunRight);
    float squareSun = (dot(rayDir, sunDir) > 0.0 ? step(max(abs(dot(rayDir, sunRight)), abs(dot(rayDir, sunOrthoUp))), 0.058) : 0.0)
        * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += vec3(1.15, 1.02, 0.78) * squareSun * 2.4;

    vec3 moonRight = normalize(cross(abs(moonDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0), moonDir));
    vec3 moonOrthoUp = cross(moonDir, moonRight);
    float squareMoon = (dot(rayDir, moonDir) > 0.0 ? step(max(abs(dot(rayDir, moonRight)), abs(dot(rayDir, moonOrthoUp))), 0.048) : 0.0)
        * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.80, 0.88, 1.0) * squareMoon * 1.25;

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = vanillaaSkyHash(floor(rayDir * 220.0));
        if (sh > 0.995) sky += vec3(0.88, 0.92, 1.0) * smoothstep(0.995, 0.9995, sh) * nightF * (1.0 - overcast);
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
    // Classic clean Minecraft blocky flat clouds at Y = 192
    float dy = 192.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 35.0, 1800.0);
    vec2 cell = floor(((camWorldPos.xz + rayDir.xz * t) + vec2(timeSec * 2.5, 0.0)) / 12.0);
    float n = vanillaaHash21(floor(cell * 0.4)) * 0.7 + vanillaaHash21(floor(cell * 0.8) + 11.0) * 0.3;
    if (n < mix(0.60, 0.42, rainStrength)) {
        return vec4(0.0);
    }
    float dayF = smoothstep(-0.08, 0.25, sunDir.y);
    vec3 col = mix(vec3(0.10, 0.12, 0.18), vec3(0.98, 0.98, 0.96), dayF);
    float alpha = 0.75 * smoothstep(0.02, 0.12, abs(rayDir.y)) * exp(-t * 0.0006);
    return vec4(col, alpha);
}
