#version 460 core
#include "include/common_structs.glsl"

// Layer 2 Entity / Kinetic Forward Pass into HDR + Depth (5 SSBOs <= 8)

struct Layer2Vertex {
    vec4 posU;
    vec4 normalV;
};

struct Layer2Instance {
    uvec4 drawMeta; // x=firstVertex, y=vertexCount, z=poseId, w=materialId (0xFFFFFFFFu = raw atlas UV)
    uvec4 meshMeta; // x=lightPacked, y=kineticIdPlusOne, z=meshletStart, w=meshletCount
};

layout(std430, binding = 0) readonly buffer Layer2VertexBuffer {
    Layer2Vertex b_Vertices[];
};

layout(std430, binding = 1) readonly buffer Layer2InstanceBuffer {
    Layer2Instance b_Instances[];
};

layout(std430, binding = 2) readonly buffer PoseTransformBuffer {
    PoseTransform b_Poses[];
};

layout(std430, binding = 3) readonly buffer KineticInstanceBuffer {
    KineticInstance b_Kinetics[];
};

layout(std430, binding = 4) readonly buffer MaterialTableBuffer {
    MaterialEntry b_Materials[];
};

layout(location = 1) uniform vec3 u_OriginOffset;

layout(location = 0) out vec3 v_WorldNormal;
layout(location = 1) out vec2 v_AtlasUv;
layout(location = 2) flat out vec3 v_Tint;
layout(location = 3) flat out vec2 v_Light01;
layout(location = 4) out vec3 v_CamRelPos;

vec3 rotateAroundAxis(vec3 p, vec3 axis, float angle) {
    float s = sin(angle);
    float c = cos(angle);
    return p * c + cross(axis, p) * s + axis * dot(axis, p) * (1.0 - c);
}

void main() {
    uint instIdx = uint(gl_BaseInstance);
    Layer2Instance inst = b_Instances[instIdx];
    Layer2Vertex vtx = b_Vertices[uint(gl_VertexID)];

    vec3 localPos = vtx.posU.xyz;
    vec3 localNrm = vtx.normalV.xyz;
    if (inst.meshMeta.y > 0u) {
        KineticInstance kin = b_Kinetics[inst.meshMeta.y - 1u];
        float phase = computeKineticPhase(kin);
        vec3 ax = normalize(kin.rotAxis);
        localPos = rotateAroundAxis(localPos - kin.localPos, ax, phase) + kin.localPos;
        localNrm = rotateAroundAxis(localNrm, ax, phase);
    }

    PoseTransform pose = b_Poses[inst.drawMeta.z];
    vec3 camRel = vec3(
        dot(pose.currRow0, vec4(localPos, 1.0)),
        dot(pose.currRow1, vec4(localPos, 1.0)),
        dot(pose.currRow2, vec4(localPos, 1.0))
    ) + u_OriginOffset;
    vec3 rawNrm = vec3(
        dot(pose.currRow0.xyz, localNrm),
        dot(pose.currRow1.xyz, localNrm),
        dot(pose.currRow2.xyz, localNrm)
    );
    float nLen = length(rawNrm);
    v_WorldNormal = (nLen > 1e-5) ? (rawNrm / nLen) : vec3(0.0, 1.0, 0.0);
    v_CamRelPos = camRel;
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    vec2 rawUv = vec2(vtx.posU.w, vtx.normalV.w);
    uint matId = inst.drawMeta.w;
    if (matId == 0xFFFFFFFFu) {
        v_AtlasUv = rawUv;
        v_Tint = vec3(1.0);
    } else {
        MaterialEntry mat = b_Materials[matId];
        v_AtlasUv = mapAtlasUv(rawUv, mat.atlasUvRect);
        v_Tint = decodeMaterialTint(mat.tintPacked);
    }
    uint lp = inst.meshMeta.x;
    v_Light01 = vec2(float((lp >> 20u) & 0xFu) / 15.0, float((lp >> 4u) & 0xFu) / 15.0);
}
