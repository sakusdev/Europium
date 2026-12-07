#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

// Pass 8-1a Fragment: World-space multi-octave wave water, Beer-Lambert depth absorption,
// shallow caustics, sun/moon specular sparkle, dynamic lights, and Screen-Space Reflection (SPEC §6 Pass 8).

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
    w += sin(xz.x * 1.45 + xz.y * 0.65 + t * 1.85) * 0.45;
    w += sin(xz.x * -0.95 + xz.y * 1.75 - t * 1.45) * 0.30;
    w += cos(xz.x * 3.10 + xz.y * 2.35 + t * 2.75) * 0.16;
    w += sin(xz.x * 5.20 - xz.y * 4.40 - t * 3.40) * 0.09;
    return w;
}

void main() {
    vec3 V = normalize(-v_CamRelPos);
    float timeSec = (float(u_Frame.currTick) + u_Frame.partialTick) * 0.05;
    vec3 worldPos = vec3(u_Frame.camBlock) + u_Frame.camFrac + v_CamRelPos;

    // World-space finite-difference normal perturbation (camera-walk stable)
    const float eps = 0.06;
    float h0 = waterWaveHeight(worldPos.xz, timeSec);
    float hx = waterWaveHeight(worldPos.xz + vec2(eps, 0.0), timeSec);
    float hz = waterWaveHeight(worldPos.xz + vec2(0.0, eps), timeSec);
    float dhx = (hx - h0) / eps;
    float dhz = (hz - h0) / eps;
    vec3 nBase = normalize(v_Normal);
    vec3 N = normalize(nBase + vec3(-dhx * 0.036, 0.0, -dhz * 0.036));
    if (dot(N, V) < 0.0) {
        N = -N;
    }

    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    vec2 light01 = vec2(unpackUniformSectionLight(v_SecLightMeta.x));
    fp16 skyB = fp16(clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));
    fp16vec3 lightCol = computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), skyB);
    vec3 deepTint = texel.rgb * v_TintAndFlags * vec3(lightCol) * vec3(0.45, 0.85, 1.05);

    // Beer-Lambert depth absorption & shallow caustics against opaque scene depth
    ivec2 depthDims = max(textureSize(u_DepthBuffer, 0), ivec2(1));
    vec2 screenUv = clamp(gl_FragCoord.xy / vec2(depthDims), vec2(0.0), vec2(1.0));
    float bedDepth = textureLod(u_DepthBuffer, screenUv, 0.0).r;
    vec3 waterBody = deepTint;
    float waterDepth = 12.0;
    if (bedDepth > 0.0) {
        vec3 bedRel = reconstructCamRelFromDepth(screenUv, bedDepth);
        waterDepth = clamp(length(bedRel - v_CamRelPos), 0.0, 24.0);
        vec3 bedHdr = textureLod(u_HdrColorTex, screenUv, 0.0).rgb;
        vec3 transmittance = exp(-waterDepth * vec3(0.42, 0.14, 0.065));

        vec3 bedWorld = vec3(u_Frame.camBlock) + u_Frame.camFrac + bedRel;
        float c0 = abs(sin(bedWorld.x * 2.2 + timeSec * 1.4) + cos(bedWorld.z * 2.4 - timeSec * 1.1));
        float caustics = pow(clamp(1.0 - c0 * 0.55, 0.0, 1.0), 3.0) * 0.35 * light01.x * float(skyB) * exp(-waterDepth * 0.12);
        vec3 bedLit = bedHdr * (1.0 + caustics);
        waterBody = bedLit * transmittance + deepTint * (vec3(1.0) - transmittance);
    }

    // 14-step Screen-Space Reflection with live Sky LUT fallback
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
    for (int i = 1; i <= 14; i++) {
        float t = float(i) * float(i) * 0.09 + float(i) * 0.35;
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
        if (sceneDepth > 0.0 && ndc.z <= sceneDepth && (sceneDepth - ndc.z) < 0.05) {
            hitUv = uv;
            break;
        }
    }
    if (hitUv.x >= 0.0) {
        vec2 edgeFade = smoothstep(vec2(0.0), vec2(0.08), hitUv) * smoothstep(vec2(1.0), vec2(0.92), hitUv);
        ssrColor = mix(ssrColor, textureLod(u_HdrColorTex, hitUv, 0.0).rgb, edgeFade.x * edgeFade.y);
    }

    float fresnel = clamp(0.03 + 0.97 * pow(1.0 - max(dot(N, V), 0.0), 4.5), 0.05, 0.92);
    vec3 lit = mix(waterBody, ssrColor, fresnel);

    // Sun & Moon crisp specular sparkle glints on waves
    float rain = clamp(u_Env.skyColorAndRain.w, 0.0, 1.0);
    vec3 sunRaw = u_Frame.sunDirAndIntensity.xyz;
    vec3 sunDir = (length(sunRaw) > 1e-4) ? normalize(sunRaw) : vec3(0.35, 0.85, 0.39);
    if (sunDir.y > -0.05) {
        vec3 Hsun = normalize(sunDir + V);
        float glint = pow(max(dot(N, Hsun), 0.0), 160.0) * light01.x * (1.0 - rain * 0.88) * smoothstep(-0.05, 0.12, sunDir.y);
        lit += u_Env.sunColorAndDayTime.rgb * glint * 2.2;
    }
    vec3 moonRaw = u_Env.moonDirAndPhase.xyz;
    vec3 moonDir = (length(moonRaw) > 1e-4) ? normalize(moonRaw) : -sunDir;
    if (moonDir.y > 0.02 && sunDir.y < 0.05) {
        vec3 Hmoon = normalize(moonDir + V);
        float mGlint = pow(max(dot(N, Hmoon), 0.0), 96.0) * light01.x * (1.0 - rain * 0.85) * smoothstep(0.02, 0.20, moonDir.y);
        lit += vec3(0.62, 0.78, 1.0) * mGlint * 0.55;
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
                    float specL = pow(max(dot(N, Hl), 0.0), 48.0);
                    lit += lightsCol[li].rgb * (inten * att * (0.28 + specL * 1.15));
                }
            }
        }
    }

    float depthAlpha = clamp(1.0 - exp(-waterDepth * 0.35), 0.48, 0.94);
    float alpha = clamp(max(depthAlpha, fresnel * 0.85), 0.50, 0.96);
    o_Color = vec4(max(lit, vec3(0.0)), alpha);
}
