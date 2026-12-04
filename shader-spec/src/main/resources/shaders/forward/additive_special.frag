#version 460 core
#include "include/common_structs.glsl"

// Pass 8-3 Fragment: Additive / Special Forward Emissive

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 0) in vec2 v_AtlasUv;
layout(location = 1) flat in vec3 v_Tint;

layout(location = 0) out vec4 o_Color;

void main() {
    vec4 texel = texture(u_BlockAtlas, v_AtlasUv);
    if (texel.a <= 0.004) {
        discard;
    }
    o_Color = vec4(texel.rgb * v_Tint * texel.a, 1.0);
}
