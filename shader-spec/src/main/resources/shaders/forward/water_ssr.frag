#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

// Pass 8-1a Fragment: Multi-octave Gerstner & capillary wave water, dual-layer refraction &
// Snell caustics, spectral Beer-Lambert absorption, 24-step binary-refined Screen-Space Reflection,
// and Sky LUT Fresnel reflection.

layout(binding = 0) uniform sampler2D u_BlockAtlas;
layout(binding = 1) uniform sampler2D u_HdrColorTex;
layout(binding = 2) uniform sampler2D u_DepthBuffer;
layout(binding = 3) uniform sampler2D u_SkyLutTex;

layout(location = 0) in vec3 v_CamRelPos;
layout(location = 1) in vec3 v_Normal;
layout(location = 2) in vec2 v_AtlasUv;
layout(location = 3) flat in vec3 v_TintAndFlags;
layout(location = 4) flat in uvec2 v_SecLightMeta;

layout(location = 0) out vec4 o_Color;

vec3 reconstructCamRelFromDepth(vec2 uv, float depth) {
    vec4 h = u_Frame.invCurrViewProj * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return h.xyz / h.w;
}

float waterWaveHeight(vec2 xz, float t) {
    float w = 0.0;
    // Directional wind swells + capillary ripples
    float p0 = xz.x * 1.35 + xz.y * 0.62 + t * 1.95;
    float p1 = xz.x * -0.88 + xz.y * 1.68 - t * 1.52;
    float p2 = xz.x * 2.85 + xz.y * 2.15 + t * 2.65;
    float p3 = xz.x * 4.90 - xz.y * 4.10 - t * 3.30;
    float p4 = xz.x * 8.40 + xz.y * -6.20 + t * 4.60;
    w += sin(p0 + sin(p1) * 0.35) * 0.42;
    w += sin(p1) * 0.28;
    w += cos(p2) * 0.15;
    w += sin(p3) * 0.09;
    w += sin(p4) * 0.045;
    return w;
}

void main() {
    vec3 V = normalize(-v_CamRelPos);
    float timeSec = (float(u_Frame.currTick) + u_Frame.partialTick) * 0.05;
    vec3 worldPos = vec3(u_Frame.camBlock) + u_Frame.camFrac + v_CamRelPos;

    // World-space finite-difference normal perturbation
    const float eps = 0.05;
    float h0 = waterWaveHeight(worldPos.xz, timeSec);
    float hx = waterWaveHeight(worldPos.xz + vec2(eps, 0.0), timeSec);
    float hz = waterWaveHeight(worldPos.xz + vec2(0.0, eps), timeSec);
    float dhx = (hx - h0) / eps;
    float dhz = (hz - h0) / eps;
    vec3 nBase = normalize(v_Normal);
    vec3 N = normalize(nBase + vec3(-dhx * 0.032, 0.0, -dhz * 0.032));
    if (dot(N, V) < 0.0) {
        N = -N;
    }

    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    vec2 light01 = vec2(unpackUniformSectionLight(v_SecLightMeta.x));
    fp16 skyB = fp16(clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));
    fp16vec3 lightCol = computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), skyB);
    vec3 deepTint = mix(texel.rgb, vec3(0.08, 0.26, 0.32), 0.72) * v_TintAndFlags * vec3(lightCol) * vec3(0.32, 0.72, 0.92);

    // Snell refraction + Beer-Lambert depth absorption + dual-layer animated underwater caustics
    ivec2 depthDims = max(textureSize(u_DepthBuffer, 0), ivec2(1));
    vec2 screenUv = clamp(gl_FragCoord.xy / vec2(depthDims), vec2(0.0), vec2(1.0));
    float bedDepthRaw = textureLod(u_DepthBuffer, screenUv, 0.0).r;
    vec3 waterBody = deepTint;
    float waterDepth = 12.0;
    if (bedDepthRaw > 0.0) {
        vec3 rawBedRel = reconstructCamRelFromDepth(screenUv, bedDepthRaw);
        float rawWaterDepth = clamp(length(rawBedRel - v_CamRelPos), 0.0, 24.0);
        vec2 refractOffset = vec2(dhx, dhz) * clamp(rawWaterDepth * 0.008, 0.0, 0.025);
        vec2 refractUv = clamp(screenUv + refractOffset, vec2(0.002), vec2(0.998));
        float refrDepth = textureLod(u_DepthBuffer, refractUv, 0.0).r;
        // Reject refraction sample if it lands in front of the water surface
        bool useRefract = (refrDepth > 0.0) && (refrDepth <= bedDepthRaw + 0.02);
        vec2 sampleUv = useRefract ? refractUv : screenUv;
        float usedDepth = useRefract ? refrDepth : bedDepthRaw;

        vec3 bedRel = reconstructCamRelFromDepth(sampleUv, usedDepth);
        waterDepth = clamp(length(bedRel - v_CamRelPos), 0.0, 24.0);
        vec3 bedHdr = textureLod(u_HdrColorTex, sampleUv, 0.0).rgb;
        vec3 transmittance = exp(-waterDepth * vec3(0.46, 0.13, 0.075));

        vec3 bedWorld = vec3(u_Frame.camBlock) + u_Frame.camFrac + bedRel;
        float c0 = abs(sin(bedWorld.x * 2.1 + timeSec * 1.4) + cos(bedWorld.z * 2.3 - timeSec * 1.1));
        float c1 = abs(sin(bedWorld.x * -3.3 + bedWorld.z * 2.7 - timeSec * 1.7) + cos(bedWorld.z * 3.1 + timeSec * 1.3));
        float causticVal = min(pow(clamp(1.0 - c0 * 0.55, 0.0, 1.0), 3.2), pow(clamp(1.0 - c1 * 0.55, 0.0, 1.0), 2.8));
        float caustics = causticVal * 0.55 * light01.x * float(skyB) * exp(-waterDepth * 0.14);
        vec3 bedLit = bedHdr * (1.0 + caustics);
        waterBody = bedLit * transmittance + deepTint * (vec3(1.0) - transmittance);
    }

    // Binary-refined 24-step Screen-Space Reflection with live Sky LUT fallback
    vec3 R = reflect(-V, N);
    vec3 ssrColor;
    if (u_Env.featureFlags.x >= 0.5) {
        float az = atan(R.x, -R.z);
        float el = asin(clamp(R.y, -1.0, 1.0));
        vec2 lutUv = vec2(az / 6.2831853 + 0.5, el / 3.14159265 + 0.5);
        ssrColor = textureLod(u_SkyLutTex, lutUv, 0.0).rgb;
    } else {
        ssrColor = max(u_Env.skyColorAndRain.rgb, vec3(0.18, 0.30, 0.52)) * clamp(u_Frame.sunDirAndIntensity.w, 0.15, 1.0);
    }
    vec2 hitUv = vec2(-1.0);
    float prevT = 0.0;
    float hitT = 0.0;
    bool foundHit = false;
    for (int i = 1; i <= 20; i++) {
        float t = float(i) * float(i) * 0.06 + float(i) * 0.28;
        vec3 sampleRel = v_CamRelPos + R * t;
        vec4 clip = u_Frame.currViewProj * vec4(sampleRel, 1.0);
        if (clip.w <= 1e-4) {
            break;
        }
        vec3 ndc = clip.xyz / clip.w;
        vec2 uv = ndc.xy * 0.5 + 0.5;
        if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
            break;
        }
        float sceneDepth = textureLod(u_DepthBuffer, uv, 0.0).r;
        if (sceneDepth > 0.0 && ndc.z <= sceneDepth && (sceneDepth - ndc.z) < 0.055) {
            hitT = t;
            hitUv = uv;
            foundHit = true;
            break;
        }
        prevT = t;
    }
    if (foundHit) {
        // 4 binary refinement steps for razor-sharp shore & pillar reflections
        float lo = prevT;
        float hi = hitT;
        for (int b = 0; b < 4; b++) {
            float mid = 0.5 * (lo + hi);
            vec4 clip = u_Frame.currViewProj * vec4(v_CamRelPos + R * mid, 1.0);
            if (clip.w <= 1e-4) {
                break;
            }
            vec3 ndc = clip.xyz / clip.w;
            vec2 uv = ndc.xy * 0.5 + 0.5;
            if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                break;
            }
            float sd = textureLod(u_DepthBuffer, uv, 0.0).r;
            if (sd > 0.0 && ndc.z <= sd && (sd - ndc.z) < 0.055) {
                hi = mid;
                hitUv = uv;
            } else {
                lo = mid;
            }
        }
        vec2 edgeFade = smoothstep(vec2(0.0), vec2(0.07), hitUv) * smoothstep(vec2(1.0), vec2(0.93), hitUv);
        ssrColor = mix(ssrColor, textureLod(u_HdrColorTex, hitUv, 0.0).rgb, edgeFade.x * edgeFade.y);
    }

    float fresnel = clamp(0.02 + 0.98 * pow(1.0 - max(dot(N, V), 0.0), 5.0), 0.02, 0.96);
    vec3 lit = mix(waterBody, ssrColor, fresnel);

    // Sun & Moon crisp specular sparkle glints on waves
    float rain = clamp(u_Env.skyColorAndRain.w, 0.0, 1.0);
    vec3 sunRaw = u_Frame.sunDirAndIntensity.xyz;
    vec3 sunDir = (length(sunRaw) > 1e-4) ? normalize(sunRaw) : vec3(0.35, 0.85, 0.39);
    if (sunDir.y > -0.05) {
        vec3 Hsun = normalize(sunDir + V);
        float glint = pow(max(dot(N, Hsun), 0.0), 220.0) * light01.x * (1.0 - rain * 0.88) * smoothstep(-0.05, 0.12, sunDir.y);
        lit += u_Env.sunColorAndDayTime.rgb * glint * 2.8;
    }
    vec3 moonRaw = u_Env.moonDirAndPhase.xyz;
    vec3 moonDir = (length(moonRaw) > 1e-4) ? normalize(moonRaw) : -sunDir;
    if (moonDir.y > 0.02 && sunDir.y < 0.05) {
        vec3 Hmoon = normalize(moonDir + V);
        float mGlint = pow(max(dot(N, Hmoon), 0.0), 110.0) * light01.x * (1.0 - rain * 0.85) * smoothstep(0.02, 0.20, moonDir.y);
        lit += vec3(0.62, 0.78, 1.0) * mGlint * 0.65;
    }

    // Handheld dynamic light illumination on water
    if (u_Env.featureFlags.y > 0.5) {
        vec4 lightsPos[2] = vec4[2](u_Env.heldLightMainPosRange, u_Env.heldLightOffPosRange);
        vec4 lightsCol[2] = vec4[2](u_Env.heldLightMainColorInt, u_Env.heldLightOffColorInt);
        for (int li = 0; li < 2; li++) {
            float rad = lightsPos[li].w;
            float inten = lightsCol[li].w;
            if (rad > 0.0 && inten > 0.0) {
                vec3 toL = lightsPos[li].xyz - v_CamRelPos;
                float d2 = dot(toL, toL);
                if (d2 < rad * rad) {
                    float d = sqrt(max(d2, 1e-6));
                    vec3 L = toL / d;
                    vec3 Hl = normalize(L + V);
                    float att = pow(clamp(1.0 - d / rad, 0.0, 1.0), 1.6);
                    float specL = pow(max(dot(N, Hl), 0.0), 64.0);
                    lit += lightsCol[li].rgb * (inten * att * (0.28 + specL * 1.25));
                }
            }
        }
    }

    float depthAlpha = clamp(1.0 - exp(-waterDepth * 0.38), 0.42, 0.94);
    float alpha = clamp(max(depthAlpha, fresnel * 0.88), 0.45, 0.97);
    o_Color = vec4(max(lit, vec3(0.0)), alpha);
}
