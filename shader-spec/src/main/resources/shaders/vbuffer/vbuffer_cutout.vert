#version 460 core
#include "include/common_structs.glsl"

// Pass 3b V-Buffer Cutout Vertex Pulling Shader (SPEC C1 + C2 + C5 + §7.2 Pass 3b)
// Pass-local SSBO bindings: 0..6 (7 <= 8 SSBOs per stage).

layout(std430, binding = 0) readonly buffer SectionTableBuffer {
    SectionInfo b_Sections[];
};

layout(std430, binding = 1) readonly buffer VisibleClusterBuffer {
    uint b_VisibleClusterMeta[];
};

layout(std430, binding = 2) readonly buffer CompactedPrimBuffer {
    uint b_CompactedPrims[];
};

layout(std430, binding = 3) readonly buffer AxisQuadBuffer {
    PackedAxisQuad b_AxisQuads[];
};

layout(std430, binding = 4) readonly buffer SubVoxelQuadBuffer {
    SubVoxelQuad b_SubVoxelQuads[];
};

layout(std430, binding = 5) readonly buffer ClusterMetaBuffer {
    ClusterMeta b_Clusters[];
};

layout(std430, binding = 6) readonly buffer MaterialTableBuffer {
    MaterialEntry b_Materials[];
};

layout(binding = 0) uniform sampler2D u_BlockAtlas;

layout(location = 0) uniform uint u_LayerBase;

layout(location = 0) flat out uint v_VisWord;
layout(location = 1) out vec2 v_LocalUv;
layout(location = 2) flat out vec4 v_AtlasUvRect;
layout(location = 3) flat out float v_AlphaCutoff;
layout(location = 4) flat out uint v_IsAxisQuad;
layout(location = 5) out float v_Lod;
layout(location = 6) flat out vec2 v_SizeWH;
layout(location = 7) flat out uint v_UvOrient;
layout(location = 8) flat out uint v_BucketID;
layout(location = 9) flat out float v_Layer0;
layout(location = 10) flat out float v_Layer1;
layout(location = 11) flat out float v_AnimFrac;
layout(location = 12) flat out uint v_PbrFlags;

const uint kCornerLUT[6] = uint[6](0u, 1u, 2u, 2u, 1u, 3u);

void main() {
    uint quadInstance = uint(gl_VertexID) / 6u;
    uint cornerIdx = kCornerLUT[uint(gl_VertexID) % 6u];

    uint primWord = b_CompactedPrims[u_LayerBase + quadInstance];
    uint visClusterIdx = decodeVBufferClusterIdx(primWord);
    uint localPrimID = decodeVBufferLocalPrimID(primWord);

    uint clusterIdx = b_VisibleClusterMeta[visClusterIdx];
    ClusterMeta meta = b_Clusters[clusterIdx];
    uint layerID = meta.layerAndFlags & 0x7u;
    uint primIndex = meta.primitiveOffset + localPrimID;

    vec3 localPos;
    vec2 localUv;
    vec3 normal;
    vec2 sizeWH;
    uint uvOrient;
    float uvPerWorld;
    uint sectionID;
    uint materialID;
    if (layerID == 0u) {
        PackedAxisQuad q = b_AxisQuads[primIndex];
        vec3 origin;
        vec3 axisU;
        vec3 axisV;
        decodeAxisQuadBasis(q, origin, axisU, axisV, normal, sizeWH);
        vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));
        localPos = origin + axisU * (c.x * sizeWH.x) + axisV * (c.y * sizeWH.y);
        localUv = c * sizeWH;
        uvOrient = (q.posAndSize >> 25u) & 0x7u;
        uvPerWorld = 1.0;
        sectionID = q.sectionAndMeta & 0xFFFFFu;
        materialID = q.materialAndUV & 0xFFFFu;
    } else {
        SubVoxelQuad q = b_SubVoxelQuads[primIndex];
        vec3 p0 = decodeSubVoxelP0(q);
        vec3 e1 = decodeSubVoxelE1(q);
        vec3 e2 = decodeSubVoxelE2(q);
        normal = normalize(cross(e1, e2));
        vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));
        localPos = p0 + e1 * c.x + e2 * c.y;
        localUv = decodeSubVoxelUv(q, c);
        sizeWH = vec2(1.0);
        uvOrient = 0u;
        vec2 uv0 = vec2(float(q.w5 & 0x3FFu), float((q.w5 >> 10u) & 0x3FFu)) / 1023.0;
        vec2 uv1 = vec2(float((q.w5 >> 20u) & 0x3FFu), float(q.w6 & 0x3FFu)) / 1023.0;
        vec2 uv2 = vec2(float((q.w6 >> 10u) & 0x3FFu), float((q.w6 >> 20u) & 0x3FFu)) / 1023.0;
        float rate1 = length(uv1 - uv0) / max(length(e1), 1e-4);
        float rate2 = length(uv2 - uv0) / max(length(e2), 1e-4);
        uvPerWorld = max(max(rate1, rate2), 1e-4);
        sectionID = decodeSubVoxelSectionID(q);
        materialID = decodeSubVoxelMaterialID(q);
    }

    MaterialEntry mat = b_Materials[materialID];
    SectionInfo sec = b_Sections[sectionID];
    vec3 camRel = sectionToCameraRelative(sec, localPos);
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    bool arrayBacked = ((mat.pbrFlags & 1u) != 0u) && (mat.bucketID < 5u);
    float lod;
    if (arrayBacked) {
        float dim = float(16u << mat.bucketID);
        vec2 texSize = vec2(dim);
        int texLevels = int(5u + mat.bucketID);
        lod = computeCutoutLod(camRel, normal, uvPerWorld * dim, vec4(0.0, 0.0, 1.0, 1.0), texSize, texLevels);
    } else {
        vec2 atlasSize = vec2(textureSize(u_BlockAtlas, 0));
        int atlasLevels = textureQueryLevels(u_BlockAtlas);
        float spriteTexels = max(abs(mat.atlasUvRect.z) * atlasSize.x, abs(mat.atlasUvRect.w) * atlasSize.y);
        lod = computeCutoutLod(camRel, normal, uvPerWorld * spriteTexels, mat.atlasUvRect, atlasSize, atlasLevels);
    }

    float layer0 = float(mat.baseLayer);
    float layer1 = layer0;
    float animFrac = 0.0;
    if (arrayBacked && mat.frameCount > 1u) {
        float frameTime = max(mat.frameTime, 1.0);
        float animPos = mod((float(u_Frame.currTick) + u_Frame.partialTick) / frameTime, float(mat.frameCount));
        uint frame0 = uint(floor(animPos)) % mat.frameCount;
        layer0 = float(mat.baseLayer + frame0);
        if ((mat.pbrFlags & 4u) != 0u) {
            uint frame1 = (frame0 + 1u) % mat.frameCount;
            layer1 = float(mat.baseLayer + frame1);
            animFrac = fract(animPos);
        }
    }

    v_VisWord = primWord;
    v_LocalUv = localUv;
    v_AtlasUvRect = mat.atlasUvRect;
    v_AlphaCutoff = mat.alphaCutoff;
    v_IsAxisQuad = (layerID == 0u) ? 1u : 0u;
    v_Lod = lod;
    v_SizeWH = sizeWH;
    v_UvOrient = uvOrient;
    v_BucketID = mat.bucketID;
    v_Layer0 = layer0;
    v_Layer1 = layer1;
    v_AnimFrac = animFrac;
    v_PbrFlags = mat.pbrFlags;
}
