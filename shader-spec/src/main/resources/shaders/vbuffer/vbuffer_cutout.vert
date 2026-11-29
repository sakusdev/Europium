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

layout(location = 0) uniform uint u_LayerBase;
layout(location = 1) uniform uint u_LayerKind; // 0 = Layer 1a (PackedAxisQuad), 1 = Layer 1b (SubVoxelQuad)

layout(location = 0) flat out uint v_VisWord;
layout(location = 1) out vec2 v_LocalUv;
layout(location = 2) flat out vec4 v_AtlasUvRect;
layout(location = 3) flat out float v_AlphaCutoff;
layout(location = 4) flat out uint v_IsAxisQuad;

const uint kCornerLUT[6] = uint[6](0u, 1u, 2u, 2u, 1u, 3u);

void main() {
    uint quadInstance = uint(gl_VertexID) / 6u;
    uint cornerIdx = kCornerLUT[uint(gl_VertexID) % 6u];

    uint primWord = b_CompactedPrims[u_LayerBase + quadInstance];
    uint visClusterIdx = decodeVBufferClusterIdx(primWord);
    uint localPrimID = decodeVBufferLocalPrimID(primWord);

    uint clusterIdx = b_VisibleClusterMeta[visClusterIdx];
    ClusterMeta meta = b_Clusters[clusterIdx];
    uint primIndex = meta.primitiveOffset + localPrimID;

    vec3 localPos;
    vec2 localUv;
    uint sectionID;
    uint materialID;
    if (u_LayerKind == 0u) {
        PackedAxisQuad q = b_AxisQuads[primIndex];
        vec3 unusedNormal;
        decodeAxisQuadCorner(q, cornerIdx, localPos, unusedNormal, localUv);
        sectionID = q.sectionAndMeta & 0xFFFFFu;
        materialID = q.materialAndUV & 0xFFFFu;
    } else {
        SubVoxelQuad q = b_SubVoxelQuads[primIndex];
        vec3 p0 = decodeSubVoxelP0(q);
        vec3 e1 = decodeSubVoxelE1(q);
        vec3 e2 = decodeSubVoxelE2(q);
        vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));
        localPos = p0 + e1 * c.x + e2 * c.y;
        localUv = decodeSubVoxelUv(q, c);
        sectionID = decodeSubVoxelSectionID(q);
        materialID = decodeSubVoxelMaterialID(q);
    }

    MaterialEntry mat = b_Materials[materialID];
    SectionInfo sec = b_Sections[sectionID];
    vec3 camRel = sectionToCameraRelative(sec, localPos);
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    v_VisWord = primWord;
    v_LocalUv = localUv;
    v_AtlasUvRect = mat.atlasUvRect;
    v_AlphaCutoff = mat.alphaCutoff;
    v_IsAxisQuad = (u_LayerKind == 0u) ? 1u : 0u;
}
