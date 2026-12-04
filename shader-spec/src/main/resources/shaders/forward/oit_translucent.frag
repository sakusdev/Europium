#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

// Pass 8-2 Fragment: McGuire & Bavoil Weighted-Blended OIT Accumulation (SPEC §6 Pass 8)

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 0) in vec3 v_CamRelPos;
layout(location = 1) in vec3 v_Normal;
layout(location = 2) in vec2 v_AtlasUv;
layout(location = 3) flat in vec3 v_Tint;
layout(location = 4) flat in uvec2 v_SecLightMeta;

layout(location = 0) out vec4 o_Accum;  // RGBA16F: rgb = color * alpha * w, a = alpha * w
layout(location = 1) out float o_Reveal; // R8: product(1 - alpha)

void main() {
    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    if (texel.a <= 0.004) {
        discard;
    }

    bool emissive = (v_SecLightMeta.y & 8u) != 0u;
    vec2 light01 = vec2(unpackUniformSectionLight(v_SecLightMeta.x));
    fp16 skyB = fp16(clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));
    fp16vec3 lightCol = emissive ? fp16vec3(1.0) : computeVanillaLightmapColor(fp16(light01.x), fp16(light01.y), skyB);
    fp16 dirShade = emissive ? fp16(1.0) : computeVanillaDirectionalShade(fp16vec3(v_Normal));
    vec3 color = texel.rgb * v_Tint * vec3(lightCol) * float(dirShade);

    float dist = max(length(v_CamRelPos), 0.1);
    float a = clamp(texel.a, 0.0, 1.0);
    // Depth-aware OIT weight: closer surfaces dominate smoothly under Reversed-Z
    float w = clamp(pow(min(1.0, a * 10.0) + 0.01, 3.0) * 1e2 * pow(1.0 / (1.0 + dist * 0.05), 2.0), 1e-2, 3e3);
    o_Accum = vec4(color * a, a) * w;
    o_Reveal = a;
}
