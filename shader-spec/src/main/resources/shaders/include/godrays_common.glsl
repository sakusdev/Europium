#pragma once

// Screen-Space Volumetric Godrays (Crepuscular Sun Shafts) shared with Pass 10 composite.
// Zero extra texture/SSBO bindings: reads existing u_RevDepth + FrameUBO/EnvironmentUBO.

vec3 computeScreenSpaceGodrays(
    sampler2D revDepthTex,
    vec2 uv,
    ivec2 pixel,
    float strength,
    vec3 tintColor
) {
    if (strength <= 0.01) {
        return vec3(0.0);
    }
    if (abs(u_Env.eyeAndDimension.w) > 0.5 || u_Env.eyeAndDimension.z > 0.5) {
        return vec3(0.0);
    }
    vec3 rawSun = u_Frame.sunDirAndIntensity.xyz;
    float sunLen = length(rawSun);
    if (sunLen <= 1e-4) {
        return vec3(0.0);
    }
    vec3 sunDir = rawSun / sunLen;
    if (sunDir.y < -0.06) {
        return vec3(0.0);
    }

    // Project sun direction at infinity (w = 0.0) so walking/view-bobbing causes zero shift.
    vec4 sunClip = u_Frame.currViewProj * vec4(sunDir, 0.0);
    if (sunClip.w <= 0.05) {
        return vec3(0.0);
    }
    vec2 sunUv = (sunClip.xy / sunClip.w) * 0.5 + 0.5;
    if (any(lessThan(sunUv, vec2(-0.35))) || any(greaterThan(sunUv, vec2(1.35)))) {
        return vec3(0.0);
    }

    float aspect = max(u_Frame.jitterAndRes.z / max(u_Frame.jitterAndRes.w, 1.0), 0.5);
    vec2 aspectScale = vec2(aspect, 1.0);
    float sunScreenDist = length((uv - sunUv) * aspectScale);
    float radialCone = exp(-sunScreenDist * 2.1);
    if (radialCone <= 0.004) {
        return vec3(0.0);
    }

    float bayer = fract(sin(dot(vec2(pixel), vec2(12.9898, 78.233))) * 43758.5453);
    vec2 deltaUv = (sunUv - uv) * (0.72 / 12.0);
    vec2 sampleUv = uv + deltaUv * bayer;

    float accum = 0.0;
    float decay = 1.0;
    float weightSum = 0.0;
    for (int i = 0; i < 12; i++) {
        weightSum += decay;
        if (all(greaterThanEqual(sampleUv, vec2(0.0))) && all(lessThanEqual(sampleUv, vec2(1.0)))) {
            float z = textureLod(revDepthTex, sampleUv, 0.0).r;
            if (z <= 0.0) {
                accum += decay;
            }
        }
        sampleUv += deltaUv;
        decay *= 0.87;
    }

    float rain = clamp(u_Env.skyColorAndRain.w, 0.0, 1.0);
    float elevFade = smoothstep(-0.06, 0.14, sunDir.y);
    float shaft = (accum / max(weightSum, 1e-4)) * radialCone * elevFade * (1.0 - rain * 0.88);
    vec3 warmSun = mix(vec3(1.24, 0.58, 0.26), max(tintColor, vec3(0.45)), smoothstep(0.0, 0.36, max(sunDir.y, 0.0)));
    return warmSun * (shaft * strength);
}
