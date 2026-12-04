#version 460 core
#include "include/common_structs.glsl"

// Pass 5b Non-Full-Block / Leaf Shadow Map Fragment Shader (C4 constant switch).

layout(binding = 0) uniform sampler2D u_BlockAtlas;
layout(binding = 1) uniform sampler2DArray u_Bucket0;
layout(binding = 2) uniform sampler2DArray u_Bucket1;
layout(binding = 3) uniform sampler2DArray u_Bucket2;
layout(binding = 4) uniform sampler2DArray u_Bucket3;
layout(binding = 5) uniform sampler2DArray u_Bucket4;

layout(std140, binding = 1) uniform ShadowUBO {
    mat4 u_LightViewProj;
    vec4 u_ShadowParams; // x=leafShadowDensity
};

layout(location = 0) flat in uvec4 v_ShadowMeta;
layout(location = 1) in vec2 v_LocalUv;
layout(location = 2) flat in vec2 v_SizeWH;
layout(location = 3) flat in vec4 v_AtlasUvRect;

float sampleShadowBucketAlpha(uint bucketID, vec2 uv, float layer) {
    if (bucketID == 0u) {
        return textureLod(u_Bucket0, vec3(uv, layer), 0.0).a;
    }
    switch (bucketID) {
        case 1u:
            return textureLod(u_Bucket1, vec3(uv, layer), 0.0).a;
        case 2u:
            return textureLod(u_Bucket2, vec3(uv, layer), 0.0).a;
        case 3u:
            return textureLod(u_Bucket3, vec3(uv, layer), 0.0).a;
        default:
            return textureLod(u_Bucket4, vec3(uv, layer), 0.0).a;
    }
}

void main() {
    uint flags = v_ShadowMeta.x;
    float alphaCutoff = uintBitsToFloat(v_ShadowMeta.y);
    if (alphaCutoff > 0.0) {
        bool isAxisQuad = ((flags >> 4u) & 1u) != 0u;
        vec2 tileUv = isAxisQuad
            ? decodeAxisQuadTileUv(v_LocalUv, v_SizeWH, v_ShadowMeta.w)
            : clamp(v_LocalUv, 0.0, 1.0);
        uint bucketID = flags & 0xFu;
        uint pbrFlags = (flags >> 8u) & 0xFFFFu;
        float layer = uintBitsToFloat(v_ShadowMeta.z);
        float alpha;
        if (((pbrFlags & 1u) != 0u) && bucketID < 5u) {
            alpha = sampleShadowBucketAlpha(bucketID, tileUv, layer);
        } else {
            vec2 atlasUv = mapAtlasUv(tileUv, v_AtlasUvRect);
            alpha = textureLod(u_BlockAtlas, atlasUv, 0.0).a;
        }
        if (alpha < alphaCutoff) {
            discard;
        }
    }
    // Optional fixed-density leaf shadow dither
    if (((flags >> 24u) & 1u) != 0u && u_ShadowParams.x > 0.0 && u_ShadowParams.x < 0.99) {
        float ign = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
        if (ign > u_ShadowParams.x) {
            discard;
        }
    }
}
