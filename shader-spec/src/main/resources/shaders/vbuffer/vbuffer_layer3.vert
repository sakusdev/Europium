#version 460 core
#include "include/common_structs.glsl"

// Pass 3a Layer 3 Dynamic V-Buffer Vertex Pulling Shader (gl_VertexID / 3 -> C2 VBufferWord)
// 1 SSBO (0 <= 8).

struct Layer3Vertex {
    vec4  posUv;       // xyz=camRel pos, w=packedUV bits
    uvec4 attrMeta;    // x=materialId, y=colorAbgr, z=lightPacked, w=octNormal16
};

layout(std430, binding = 0) readonly buffer Layer3VertexBuffer {
    Layer3Vertex b_Vertices[];
};

layout(location = 0) uniform uint u_BaseClusterId;
layout(location = 0) flat out uint v_VisWord;

void main() {
    uint vid = uint(gl_VertexID);
    Layer3Vertex vtx = b_Vertices[vid];
    gl_Position = u_Frame.currViewProj * vec4(vtx.posUv.xyz, 1.0);
    uint triId = vid / 3u;
    uint clusterOffset = triId >> 7u;
    uint localTri = triId & 0x7Fu;
    uint visCluster = (u_BaseClusterId + clusterOffset) & 0xFFFFFFu;
    v_VisWord = (visCluster << 8u) | (localTri << 1u) | 1u;
}
