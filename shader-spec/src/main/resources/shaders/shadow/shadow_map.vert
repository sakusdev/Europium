#version 460 core
#include "include/common_structs.glsl"

// Pass 5b Non-Full-Block / Leaf Shadow Map Vertex Pulling Shader (SPEC §6 Pass 5b + §7.2)
// Uses binding 1 for ShadowUBO so FrameUBO (binding 0) stays intact; 7 SSBOs (0..6 <= 8).

layout(std140, binding = 1) uniform ShadowUBO {
    mat4 u_LightViewProj;
    vec4 u_ShadowParams; // x=leafShadowDensity, y=orthoHalfExtent
};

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

layout(location = 0) flat out uvec4 v_ShadowMeta; // x=bucketID|(isAxis<<4)|(pbr<<8)|(isLeaf<<24), y=alphaCutoffBits, z=layer0Bits, w=uvOrient
layout(location = 1) out vec2 v_LocalUv;
layout(location = 2) flat out vec2 v_SizeWH;
layout(location = 3) flat out vec4 v_AtlasUvRect;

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
    uint isCutout = (meta.layerAndFlags >> 13u) & 1u;
    uint isLeaf = (meta.layerAndFlags >> 16u) & 1u;

    // SPEC §6 Pass 5b: render ONLY non-full-blocks (Layer 1b+) and cutout leaves; skip opaque full cubes (Layer 1a)!
    if (layerID == 0u && isCutout == 0u && isLeaf == 0u) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        v_ShadowMeta = uvec4(0u);
        v_LocalUv = vec2(0.0);
        v_SizeWH = vec2(1.0);
        v_AtlasUvRect = vec4(0.0);
        return;
    }

    uint primIndex = meta.primitiveOffset + localPrimID;
    vec3 localPos;
    vec2 localUv;
    vec2 sizeWH = vec2(1.0);
    uint uvOrient = 0u;
    uint sectionID;
    uint materialID;

    if (layerID == 0u) {
        PackedAxisQuad q = b_AxisQuads[primIndex];
        vec3 unusedNrm;
        decodeAxisQuadCorner(q, cornerIdx, localPos, unusedNrm, localUv);
        vec3 origin;
        vec3 axisU;
        vec3 axisV;
        decodeAxisQuadBasis(q, origin, axisU, axisV, unusedNrm, sizeWH);
        uvOrient = (q.posAndSize >> 25u) & 0x7u;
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

    SectionInfo sec = b_Sections[sectionID];
    vec3 camRel = sectionToCameraRelative(sec, localPos);
    gl_Position = u_LightViewProj * vec4(camRel, 1.0);

    MaterialEntry mat = b_Materials[materialID];
    uint flags = (mat.bucketID & 0xFu)
        | ((layerID == 0u ? 1u : 0u) << 4u)
        | ((mat.pbrFlags & 0xFFFFu) << 8u)
        | ((isLeaf & 1u) << 24u);
    v_ShadowMeta = uvec4(
        flags,
        floatBitsToUint(mat.alphaCutoff),
        floatBitsToUint(float(mat.baseLayer)),
        uvOrient
    );
    v_LocalUv = localUv;
    v_SizeWH = sizeWH;
    v_AtlasUvRect = mat.atlasUvRect;
}
