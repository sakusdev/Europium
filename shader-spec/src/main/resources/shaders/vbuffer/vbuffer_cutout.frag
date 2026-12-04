#version 460 core
#include "include/common_structs.glsl"

// Pass 3b V-Buffer Cutout Fragment Shader (SPEC C1 + C2 + C5 + §7.2 Pass 3b)
// Samples either resolution-bucketed Texture2DArray (C4 constant switch) or legacy u_BlockAtlas,
// discards below alphaCutoff, and writes exact 32-bit V-Buffer word to R32UI.

layout(binding = 0) uniform sampler2D u_BlockAtlas;
layout(binding = 1) uniform sampler2DArray u_Bucket0;
layout(binding = 2) uniform sampler2DArray u_Bucket1;
layout(binding = 3) uniform sampler2DArray u_Bucket2;
layout(binding = 4) uniform sampler2DArray u_Bucket3;
layout(binding = 5) uniform sampler2DArray u_Bucket4;

layout(location = 2) uniform uint u_StochasticAlpha;

layout(location = 0) flat in uvec4 v_PackedMeta;
layout(location = 1) in vec3 v_UvAndLod;
layout(location = 2) flat in vec4 v_AtlasUvRect;
layout(location = 3) flat in vec4 v_SizeAndLayers;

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
    uint visWord = v_PackedMeta.x;
    uint packedFlags = v_PackedMeta.y;
    bool isAxisQuad = (packedFlags & 1u) != 0u;
    uint uvOrient = (packedFlags >> 1u) & 7u;
    uint bucketID = (packedFlags >> 4u) & 0xFu;
    uint pbrFlags = (packedFlags >> 8u) & 0xFFFFu;
    float alphaCutoff = uintBitsToFloat(v_PackedMeta.z);
    float animFrac = uintBitsToFloat(v_PackedMeta.w);
    float lod = v_UvAndLod.z;

    vec2 tileUv = isAxisQuad
        ? decodeAxisQuadTileUv(v_UvAndLod.xy, v_SizeAndLayers.xy, uvOrient)
        : clamp(v_UvAndLod.xy, 0.0, 1.0);

    float alpha;
    if (((pbrFlags & 1u) != 0u) && (bucketID < 5u)) {
        alpha = sampleCutoutBucketAlpha(bucketID, tileUv, v_SizeAndLayers.z, lod);
        if (animFrac > 0.0) {
            float alpha1 = sampleCutoutBucketAlpha(bucketID, tileUv, v_SizeAndLayers.w, lod);
            alpha = mix(alpha, alpha1, animFrac);
        }
    } else {
        vec2 atlasSize = vec2(textureSize(u_BlockAtlas, 0));
        vec2 atlasUv = mapAtlasUvClamped(tileUv, v_AtlasUvRect, atlasSize, lod);
        alpha = textureLod(u_BlockAtlas, atlasUv, lod).a;
    }

    if (u_StochasticAlpha != 0u) {
        if (alpha < 0.05) {
            discard;
        }
        vec2 seed = gl_FragCoord.xy + vec2(float(u_Frame.frameIndex & 63u) * 5.588238);
        float ign = fract(52.9829189 * fract(dot(seed, vec2(0.06711056, 0.00583715))));
        float threshold = mix(alphaCutoff, 1.0, ign);
        if (alpha < 0.99 && alpha < threshold) {
            discard;
        }
    } else {
        if (alpha < alphaCutoff) {
            discard;
        }
    }
    o_VBuffer = visWord;
}
