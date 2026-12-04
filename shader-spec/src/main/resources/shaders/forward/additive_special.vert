#version 460 core
#include "include/common_structs.glsl"

// Pass 8-3: Additive / Special Forward Translucent Vertex Shader (portal / beacons / emissive VFX)

layout(std430, binding = 0) readonly buffer SectionTableBuffer {
    SectionInfo b_Sections[];
};

layout(std430, binding = 1) readonly buffer TranslucentQuadBuffer {
    TranslucentQuad b_TranslucentQuads[];
};

layout(std430, binding = 2) readonly buffer MaterialTableBuffer {
    MaterialEntry b_Materials[];
};

layout(location = 0) uniform uint u_QuadBaseOffset;

layout(location = 0) out vec2 v_AtlasUv;
layout(location = 1) flat out vec3 v_Tint;

const uint kCornerLUT[6] = uint[6](0u, 1u, 2u, 2u, 1u, 3u);

void main() {
    uint quadIdx = u_QuadBaseOffset + (uint(gl_VertexID) / 6u);
    uint cornerIdx = kCornerLUT[uint(gl_VertexID) % 6u];
    vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));

    TranslucentQuad q = b_TranslucentQuads[quadIdx];
    vec3 localPos = decodeTranslucentP0(q) + decodeTranslucentE1(q) * c.x + decodeTranslucentE2(q) * c.y;
    SectionInfo sec = b_Sections[decodeTranslucentSectionID(q)];
    vec3 camRel = sectionToCameraRelative(sec, localPos);
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    MaterialEntry mat = b_Materials[decodeTranslucentMaterialID(q)];
    v_AtlasUv = mapAtlasUv(decodeTranslucentUv(q, c), mat.atlasUvRect);
    v_Tint = decodeMaterialTint(mat.tintPacked);
}
