#version 460 core
#include "include/common_structs.glsl"

// Pass 3b V-Buffer Cutout Fragment Shader (SPEC §6 Pass 3b + M5)
// Samples block atlas alpha, discards below alphaCutoff, and writes exact 32-bit V-Buffer word to R32UI.

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 0) flat in uint v_VisWord;
layout(location = 1) in vec2 v_LocalUv;
layout(location = 2) flat in vec4 v_AtlasUvRect;
layout(location = 3) flat in float v_AlphaCutoff;
layout(location = 4) flat in uint v_IsAxisQuad;

layout(location = 0) out uint o_VBuffer;

void main() {
    vec2 atlasUv = (v_IsAxisQuad != 0u)
        ? decodeAxisQuadSpriteUv(v_LocalUv, v_AtlasUvRect)
        : mapAtlasUv(v_LocalUv, v_AtlasUvRect);
    float alpha = textureLod(u_BlockAtlas, atlasUv, 0.0).a;
    if (alpha < v_AlphaCutoff) {
        discard;
    }
    o_VBuffer = v_VisWord;
}
