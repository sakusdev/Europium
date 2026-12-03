#version 460 core
#include "include/common_structs.glsl"

// Pass 3b V-Buffer Cutout Fragment Shader (SPEC §6 Pass 3b + §4.2 + C4)
// Samples either resolution-bucketed Texture2DArray (C4 constant switch) or legacy u_BlockAtlas,
// discards below alphaCutoff, and writes exact 32-bit V-Buffer word to R32UI.

layout(binding = 0) uniform sampler2D u_BlockAtlas;
layout(binding = 1) uniform sampler2DArray u_Bucket0;
layout(binding = 2) uniform sampler2DArray u_Bucket1;
layout(binding = 3) uniform sampler2DArray u_Bucket2;
layout(binding = 4) uniform sampler2DArray u_Bucket3;
layout(binding = 5) uniform sampler2DArray u_Bucket4;

layout(location = 2) uniform uint u_StochasticAlpha;

layout(location = 0) flat in uint v_VisWord;
layout(location = 1) in vec2 v_LocalUv;
layout(location = 2) flat in vec4 v_AtlasUvRect;
layout(location = 3) flat in float v_AlphaCutoff;
layout(location = 4) flat in uint v_IsAxisQuad;
layout(location = 5) in float v_Lod;
layout(location = 6) flat in vec2 v_SizeWH;
layout(location = 7) flat in uint v_UvOrient;
layout(location = 8) flat in uint v_BucketID;
layout(location = 9) flat in float v_Layer0;
layout(location = 10) flat in float v_Layer1;
layout(location = 11) flat in float v_AnimFrac;
layout(location = 12) flat in uint v_PbrFlags;

layout(location = 0) out uint o_VBuffer;

float sampleCutoutBucketAlpha(uint bucketID, vec2 uv, float layer, float lod) {
    if (bucketID == 0u) {
        return textureLod(u_Bucket0, vec3(uv, layer), lod).a;
    }
    switch (bucketID) {
        case 1u:
            return textureLod(u_Bucket1, vec3(uv, layer), lod).a;
        case 2u:
            return textureLod(u_Bucket2, vec3(uv, layer), lod).a;
        case 3u:
            return textureLod(u_Bucket3, vec3(uv, layer), lod).a;
        default:
            return textureLod(u_Bucket4, vec3(uv, layer), lod).a;
    }
}

void main() {
    vec2 tileUv = (v_IsAxisQuad != 0u)
        ? decodeAxisQuadTileUv(v_LocalUv, v_SizeWH, v_UvOrient)
        : clamp(v_LocalUv, 0.0, 1.0);

    float alpha;
    if (((v_PbrFlags & 1u) != 0u) && (v_BucketID < 5u)) {
        alpha = sampleCutoutBucketAlpha(v_BucketID, tileUv, v_Layer0, v_Lod);
        if (v_AnimFrac > 0.0) {
            float alpha1 = sampleCutoutBucketAlpha(v_BucketID, tileUv, v_Layer1, v_Lod);
            alpha = mix(alpha, alpha1, v_AnimFrac);
        }
    } else {
        vec2 atlasSize = vec2(textureSize(u_BlockAtlas, 0));
        vec2 atlasUv = mapAtlasUvClamped(tileUv, v_AtlasUvRect, atlasSize, v_Lod);
        alpha = textureLod(u_BlockAtlas, atlasUv, v_Lod).a;
    }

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
