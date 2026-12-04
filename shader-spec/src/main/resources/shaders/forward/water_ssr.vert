#version 460 core
#include "include/common_structs.glsl"

// Pass 8-1a: Forward Water with Analytical Normal Perturbation + Screen-Space Reflection (SPEC §6 Pass 8)
// 3 SSBOs (0..2 <= 8).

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

layout(location = 0) out vec3 v_CamRelPos;
layout(location = 1) out vec3 v_Normal;
layout(location = 2) out vec2 v_AtlasUv;
layout(location = 3) flat out vec3 v_TintAndFlags; // x,y,z tint; w? separate flat out
layout(location = 4) flat out uvec2 v_SecLightMeta; // x=sectionLightEntry, y=flags

const uint kCornerLUT[6] = uint[6](0u, 1u, 2u, 2u, 1u, 3u);

void main() {
    uint quadIdx = u_QuadBaseOffset + (uint(gl_VertexID) / 6u);
    uint cornerIdx = kCornerLUT[uint(gl_VertexID) % 6u];
    vec2 c = vec2(float(cornerIdx & 1u), float((cornerIdx >> 1u) & 1u));

    TranslucentQuad q = b_TranslucentQuads[quadIdx];
    vec3 p0 = decodeTranslucentP0(q);
    vec3 e1 = decodeTranslucentE1(q);
    vec3 e2 = decodeTranslucentE2(q);
    vec3 localPos = p0 + e1 * c.x + e2 * c.y;
    vec3 normal = normalize(cross(e1, e2));

    uint secId = decodeTranslucentSectionID(q);
    SectionInfo sec = b_Sections[secId];
    vec3 camRel = sectionToCameraRelative(sec, localPos);
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    uint matId = decodeTranslucentMaterialID(q);
    MaterialEntry mat = b_Materials[matId];
    vec2 uv01 = decodeTranslucentUv(q, c);
    v_AtlasUv = mapAtlasUv(uv01, mat.atlasUvRect);
    v_CamRelPos = camRel;
    v_Normal = normal;
    v_TintAndFlags = decodeMaterialTint(mat.tintPacked);
    v_SecLightMeta = uvec2(sec.lightEntry, decodeTranslucentFlags(q));
}
