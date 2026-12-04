#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 0) in vec2 v_AtlasUv;
layout(location = 1) flat in vec4 v_Color;
layout(location = 2) flat in vec3 v_Normal;
layout(location = 3) flat in vec2 v_Light01;

layout(location = 0) out vec4 o_Color;

void main() {
    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    if (texel.a < 0.05) {
        discard;
    }
    fp16 skyB = fp16(clamp(u_Frame.sunDirAndIntensity.w, 0.05, 1.0));
    fp16vec3 lightCol = computeVanillaLightmapColor(fp16(v_Light01.x), fp16(v_Light01.y), skyB);
    fp16 dirShade = computeVanillaDirectionalShade(fp16vec3(v_Normal));
    o_Color = vec4(texel.rgb * v_Color.rgb * vec3(lightCol) * float(dirShade), texel.a * v_Color.a);
}
