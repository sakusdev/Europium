#version 460 core
#include "include/common_structs.glsl"

// Pass 3b V-Buffer Cutout Fragment Shader (SPEC §6 Pass 3b + M5)
// Samples block atlas alpha, discards below alphaCutoff, and writes exact 32-bit V-Buffer word to R32UI.

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 2) uniform uint u_StochasticAlpha;

layout(location = 0) flat in uint v_VisWord;
layout(location = 1) in vec2 v_LocalUv;
layout(location = 2) flat in vec4 v_AtlasUvRect;
layout(location = 3) flat in float v_AlphaCutoff;
layout(location = 4) flat in uint v_IsAxisQuad;
layout(location = 5) in vec3 v_CamRelPos;
layout(location = 6) flat in vec3 v_Normal;
layout(location = 7) flat in vec2 v_SizeWH;
layout(location = 8) flat in uint v_UvOrient;
layout(location = 9) flat in float v_UvPerWorld;

layout(location = 0) out uint o_VBuffer;

void main() {
    vec2 atlasSize = vec2(textureSize(u_BlockAtlas, 0));
    int atlasLevels = textureQueryLevels(u_BlockAtlas);

    vec2 tileUv = (v_IsAxisQuad != 0u)
        ? decodeAxisQuadTileUv(v_LocalUv, v_SizeWH, v_UvOrient)
        : clamp(v_LocalUv, 0.0, 1.0);
    float spriteTexels = max(abs(v_AtlasUvRect.z) * atlasSize.x, abs(v_AtlasUvRect.w) * atlasSize.y);
    float texelsPerMeter = v_UvPerWorld * spriteTexels;
    float lod = computeCutoutLod(v_CamRelPos, v_Normal, texelsPerMeter, v_AtlasUvRect, atlasSize, atlasLevels);
    vec2 atlasUv = mapAtlasUvClamped(tileUv, v_AtlasUvRect, atlasSize, lod);

    float alpha = textureLod(u_BlockAtlas, atlasUv, lod).a;
    if (u_StochasticAlpha != 0u) {
        if (alpha < 0.05) {
            discard;
        }
        vec2 seed = gl_FragCoord.xy + vec2(float(u_Frame.frameIndex & 63u) * 5.588238);
        float ign = fract(52.9829189 * fract(dot(seed, vec2(0.06711056, 0.00583715))));
        float threshold = mix(v_AlphaCutoff, 1.0, ign);
        if (alpha < 0.99 && alpha < threshold) {
            discard;
        }
    } else {
        if (alpha < v_AlphaCutoff) {
            discard;
        }
    }
    o_VBuffer = v_VisWord;
}
