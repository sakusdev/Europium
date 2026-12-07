#pragma once
#define IRIS_PACK_CUSTOM_CLOUDS 1

// Pixel Perfect (LGPL-3.0) - GLSL 460 Core Quantized Cel Sky, Pixel-Art Grid Clouds & Chunky Stars
float ppSkyHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p.zxy, p.yxz + 19.19);
    return fract(p.x * p.y * p.z);
}

float ppHash21(vec2 p) {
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
    if (dimId < -0.5) return max(u_Env.fogColorAndThunder.rgb, vec3(0.10, 0.025, 0.02));
    if (dimId > 0.5) return vec3(0.018, 0.015, 0.036) + vec3(0.08, 0.04, 0.14) * exp(-abs(rayDir.y) * 5.0);

    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.5) * (1.0 - rainStrength * 0.85);
    float nightF = smoothstep(0.08, -0.22, sunDir.y);

    vec3 zenith = mix(vec3(0.012, 0.018, 0.042), vec3(0.14, 0.42, 0.92), dayF);
    vec3 horizon = mix(vec3(0.035, 0.050, 0.095), vec3(0.56, 0.82, 0.98), dayF);
    horizon = mix(horizon, vec3(1.24, 0.54, 0.24), sunset * 0.85);

    // Distinct quantized cel bands along elevation
    float qUp = floor(pow(clamp(rayDir.y, 0.0, 1.0), 0.52) * 10.0) / 10.0;
    vec3 sky = mix(horizon * 0.44, mix(horizon, zenith, qUp), smoothstep(-0.35, 0.02, rayDir.y));
    float overcast = clamp(rainStrength * 0.78 + u_Env.fogColorAndThunder.w * 0.22, 0.0, 0.95);
    sky = mix(sky, mix(vec3(0.04, 0.05, 0.07), vec3(0.35, 0.39, 0.45), dayF), overcast);

    // Crisp square pixel-art sun & moon
    vec3 sunUp = abs(sunDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 sunRight = normalize(cross(sunUp, sunDir));
    vec3 sunOrthoUp = cross(sunDir, sunRight);
    float sunBox = max(abs(dot(rayDir, sunRight)), abs(dot(rayDir, sunOrthoUp)));
    float sunDot = dot(rayDir, sunDir);
    float squareSun = (sunDot > 0.0 ? step(sunBox, 0.052) : 0.0) * (1.0 - overcast * 0.92) * smoothstep(-0.10, 0.04, sunDir.y);
    sky += mix(vec3(1.22, 0.52, 0.22), vec3(1.06, 0.98, 0.86), dayF) * (pow(max(sunDot, 0.0), 16.0) * 0.20 + squareSun * 3.2);

    float moonDot = dot(rayDir, moonDir);
    vec3 moonRight = normalize(cross(abs(moonDir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0), moonDir));
    vec3 moonOrthoUp = cross(moonDir, moonRight);
    float squareMoon = (moonDot > 0.0 ? step(max(abs(dot(rayDir, moonRight)), abs(dot(rayDir, moonOrthoUp))), 0.042) : 0.0)
        * nightF * (1.0 - overcast * 0.9);
    sky += vec3(0.75, 0.85, 1.0) * squareMoon * 1.5;

    if (nightF > 0.02 && rayDir.y > 0.02) {
        float sh = ppSkyHash(floor(rayDir * 140.0));
        if (sh > 0.992) sky += vec3(0.95, 0.97, 1.0) * nightF * (1.0 - overcast) * 0.9;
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
    // Hard-edged pixel-art blocky sky clouds (zero blur)
    float dy = 192.0 - camWorldPos.y;
    if (!((dy > 4.0 && rayDir.y > 0.02) || (dy < -4.0 && rayDir.y < -0.02))) {
        return vec4(0.0);
    }
    float t = clamp(dy / rayDir.y, 35.0, 2000.0);
    vec2 p = floor(((camWorldPos.xz + rayDir.xz * t) + vec2(timeSec * 3.0, 0.0)) / 18.0);
    float h0 = ppHash21(floor(p * 0.35));
    float h1 = ppHash21(floor(p * 0.70) + 19.0);
    float pattern = h0 * 0.65 + h1 * 0.35;
    float present = step(mix(0.56, 0.36, rainStrength), pattern);
    if (present < 0.5) {
        return vec4(0.0);
    }
    float dayF = smoothstep(-0.08, 0.28, sunDir.y);
    float sunset = exp(-abs(sunDir.y) * 6.0) * (1.0 - rainStrength * 0.85);
    vec3 cCol = mix(vec3(0.09, 0.13, 0.24), vec3(1.06, 1.06, 1.04), dayF);
    cCol = mix(cCol, vec3(1.24, 0.64, 0.36), sunset * 0.75);
    float edgeHighlight = step(0.72, pattern);
    cCol *= mix(0.84, 1.06, edgeHighlight);
    float alpha = 0.88 * smoothstep(0.02, 0.12, abs(rayDir.y)) * exp(-t * 0.00045);
    return vec4(max(cCol, vec3(0.0)), alpha);
}
