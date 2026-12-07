#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 0) in vec3 v_WorldNormal;
layout(location = 1) in vec2 v_AtlasUv;
layout(location = 2) flat in vec3 v_Tint;
layout(location = 3) flat in vec2 v_Light01;
layout(location = 4) in vec3 v_CamRelPos;

layout(location = 0) out vec4 o_Color;

void main() {
    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    if (texel.a < 0.1) {
        discard;
    }

    vec3 n = normalize(v_WorldNormal);
    vec3 dynLight = vec3(0.0);
    float heldBlk = 0.0;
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
                    float ndotl = clamp(dot(n, toL / d) * 0.65 + 0.35, 0.0, 1.0);
                    float att = pow(clamp(1.0 - d / rad, 0.0, 1.0), 1.35);
                    heldBlk = max(heldBlk, clamp(att * inten * mix(0.65, 1.0, ndotl), 0.0, 1.0));
                    dynLight += lightsCol[li].rgb * (inten * att * mix(0.65, 1.0, ndotl));
                }
            }
        }
    }

    float skyB = clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0);
    vec2 effLight = vec2(v_Light01.x, max(v_Light01.y, heldBlk));
    if (u_Env.featureFlags.x >= 0.5) {
        // Linear HDR entity lighting matching shaderpack terrain luminance
        vec3 albedoLin = pow(clamp(texel.rgb * v_Tint, vec3(0.0), vec3(1.0)), vec3(2.2));
        float sunLen = length(u_Frame.sunDirAndIntensity.xyz);
        vec3 sunDir = (sunLen > 1e-4) ? (u_Frame.sunDirAndIntensity.xyz / sunLen) : vec3(0.35, 0.85, 0.39);
        float dayF = smoothstep(0.18, 0.88, skyB);
        float ndotl = max(dot(n, sunDir), 0.0);
        vec3 ambient = mix(vec3(0.10, 0.13, 0.22), vec3(0.45, 0.58, 0.82), dayF);
        vec3 sunCol = mix(vec3(0.12, 0.14, 0.22), u_Env.sunColorAndDayTime.rgb * 0.95, dayF);
        vec3 skyC = (ambient + sunCol * ndotl) * pow(effLight.x, 1.35) * skyB;
        vec3 blkC = vec3(1.85, 1.15, 0.78) * pow(v_Light01.y, 1.95);
        vec3 hdr = albedoLin * (skyC + blkC + dynLight * 0.60 + vec3(0.025));
        o_Color = vec4(max(hdr, vec3(0.0)), 1.0);
    } else {
        fp16vec3 lightCol = computeVanillaLightmapColor(fp16(effLight.x), fp16(effLight.y), fp16(skyB));
        fp16 dirShade = computeVanillaDirectionalShade(fp16vec3(n));
        vec3 sdr = texel.rgb * v_Tint * vec3(lightCol) * float(dirShade) + texel.rgb * v_Tint * dynLight * 0.45;
        o_Color = vec4(clamp(sdr, vec3(0.0), vec3(1.0)), 1.0);
    }
}
