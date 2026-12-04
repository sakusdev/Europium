#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

// Pass 8-1a Fragment: Water surface shading + Screen-Space Reflection over opaque HDR + Depth (SPEC §6 Pass 8)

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

void main() {
    vec3 V = normalize(-v_CamRelPos);
    float timeSec = (float(u_Frame.currTick) + u_Frame.partialTick) * 0.05;
    float waveX = sin(v_CamRelPos.x * 2.3 + timeSec * 2.1) * 0.04;
    float waveZ = cos(v_CamRelPos.z * 2.7 - timeSec * 1.7) * 0.04;
    vec3 N = normalize(v_Normal + vec3(waveX, 0.0, waveZ));
    if (dot(N, V) < 0.0) {
        N = -N;
    }

    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    vec2 light01 = vec2(unpackUniformSectionLight(v_SecLightMeta.x));
    fp16 skyB = fp16(clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));
    fp16vec3 lightCol = computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), skyB);
    vec3 baseWater = texel.rgb * v_TintAndFlags * vec3(lightCol);

    // Compact 12-step screen-space reflection raymarch with Sky LUT fallback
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
    for (int i = 1; i <= 12; i++) {
        float t = float(i) * 0.65;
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
        if (sceneDepth > 0.0 && ndc.z <= sceneDepth && (sceneDepth - ndc.z) < 0.04) {
            hitUv = uv;
            break;
        }
    }
    if (hitUv.x >= 0.0) {
        ssrColor = textureLod(u_HdrColorTex, hitUv, 0.0).rgb;
    }

    float fresnel = clamp(0.04 + 0.96 * pow(1.0 - max(dot(N, V), 0.0), 4.0), 0.06, 0.90);
    vec3 lit = mix(baseWater, ssrColor, fresnel);
    float alpha = clamp(max(texel.a, 0.55) + fresnel * 0.25, 0.0, 0.96);
    o_Color = vec4(lit, alpha);
}
