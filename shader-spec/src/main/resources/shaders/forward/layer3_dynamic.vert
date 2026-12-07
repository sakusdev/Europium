#version 460 core
#include "include/common_structs.glsl"
#include "include/lighting_common.glsl"

// Layer 3 Dynamic Forward Pass into HDR + Depth (2 SSBOs <= 8)

struct Layer3Vertex {
    vec4  posUv;
    uvec4 attrMeta; // x=materialId (0xFFFFFFFFu = raw atlas UV), y=colorAbgr, z=lightPacked, w=octNormal16
};

layout(std430, binding = 0) readonly buffer Layer3VertexBuffer {
    Layer3Vertex b_Vertices[];
};

layout(std430, binding = 1) readonly buffer MaterialTableBuffer {
    MaterialEntry b_Materials[];
};

layout(location = 0) out vec2 v_AtlasUv;
layout(location = 1) flat out vec4 v_Color;
layout(location = 2) flat out vec3 v_Normal;
layout(location = 3) flat out vec2 v_Light01;
layout(location = 4) out vec3 v_CamRelPos;

vec3 decodeOctNormal16(uint packed) {
    int ix = int(packed & 0xFFFFu);
    int iy = int((packed >> 16u) & 0xFFFFu);
    if ((ix & 0x8000) != 0) ix |= ~0xFFFF;
    if ((iy & 0x8000) != 0) iy |= ~0xFFFF;
    return decodeOctNormal(vec2(float(ix), float(iy)) / 32767.0);
}

void main() {
    Layer3Vertex vtx = b_Vertices[uint(gl_VertexID)];
    v_CamRelPos = vtx.posUv.xyz;
    gl_Position = u_Frame.currViewProj * vec4(vtx.posUv.xyz, 1.0);

    uint uvBits = floatBitsToUint(vtx.posUv.w);
    vec2 uv01 = vec2(float(uvBits & 0xFFFFu), float(uvBits >> 16u)) / 65535.0;
    if (vtx.attrMeta.x == 0xFFFFFFFFu) {
        v_AtlasUv = uv01;
    } else {
        MaterialEntry mat = b_Materials[vtx.attrMeta.x];
        v_AtlasUv = mapAtlasUv(uv01, mat.atlasUvRect);
    }

    uint c = vtx.attrMeta.y;
    v_Color = vec4(
        float(c & 0xFFu) / 255.0,
        float((c >> 8u) & 0xFFu) / 255.0,
        float((c >> 16u) & 0xFFu) / 255.0,
        float((c >> 24u) & 0xFFu) / 255.0
    );
    v_Normal = decodeOctNormal16(vtx.attrMeta.w);
    uint lp = vtx.attrMeta.z;
    v_Light01 = vec2(float((lp >> 20u) & 0xFu) / 15.0, float((lp >> 4u) & 0xFu) / 15.0);
}
