#version 460 core
#include "include/common_structs.glsl"

// Pass 3a V-Buffer Opaque Vertex Pulling Shader (SPEC C2 + C5 + §7.2 Pass 3a)
// Pass-local SSBO bindings: 0..4 (<= 8 SSBOs per stage).

layout(std430, binding = 0) readonly buffer SectionTableBuffer {
    SectionInfo b_Sections[];
};

layout(std430, binding = 1) readonly buffer VisibleClusterBuffer {
    uint b_VisibleClusterMeta[]; // Maps visibleClusterIdx -> ClusterMeta index
};

layout(std430, binding = 2) readonly buffer CompactedPrimBuffer {
    uint b_CompactedPrims[]; // Exact 32-bit V-Buffer word [31..8 visCluster | 7..1 localPrim | 0 flag]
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

layout(location = 0) uniform uint u_LayerBase;
layout(location = 1) uniform uint u_LayerKind; // 0 = Layer 1a (PackedAxisQuad), 1 = Layer 1b (SubVoxelQuad)

layout(location = 0) flat out uint v_VisWord;

const uint kCornerLUT[6] = uint[6](0u, 1u, 2u, 2u, 1u, 3u);

void main() {
    uint quadInstance = uint(gl_VertexID) / 6u;
    uint cornerIdx = kCornerLUT[uint(gl_VertexID) % 6u];

    // C2: Read pre-built 32-bit V-Buffer word from CompactedPrimBuffer (never gl_VertexID >> 2 or gl_PrimitiveID)
    uint primWord = b_CompactedPrims[u_LayerBase + quadInstance];
    uint visClusterIdx = decodeVBufferClusterIdx(primWord);
    uint localPrimID = decodeVBufferLocalPrimID(primWord);

    uint clusterIdx = b_VisibleClusterMeta[visClusterIdx];
    ClusterMeta meta = b_Clusters[clusterIdx];
    uint primIndex = meta.primitiveOffset + localPrimID;

    vec3 localPos;
    uint sectionID;
    if (u_LayerKind == 0u) {
        PackedAxisQuad q = b_AxisQuads[primIndex];
        vec3 unusedNormal;
        vec2 unusedUv;
        decodeAxisQuadCorner(q, cornerIdx, localPos, unusedNormal, unusedUv);
        sectionID = q.sectionAndMeta & 0xFFFFFu;
    } else {
        SubVoxelQuad q = b_SubVoxelQuads[primIndex];
        vec3 p0 = decodeSubVoxelP0(q);
        vec3 e1 = decodeSubVoxelE1(q);
        vec3 e2 = decodeSubVoxelE2(q);
        vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));
        localPos = p0 + e1 * c.x + e2 * c.y;
        sectionID = decodeSubVoxelSectionID(q);
    }

    SectionInfo sec = b_Sections[sectionID];
    vec3 camRel = sectionToCameraRelative(sec, localPos);
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);
    v_VisWord = primWord;
}
