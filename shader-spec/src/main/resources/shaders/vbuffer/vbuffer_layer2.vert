#version 460 core
#include "include/common_structs.glsl"

// Pass 3a Layer 2 V-Buffer Vertex Pulling Shader (gl_VertexID / 3 -> exact C2 VBufferWord, flag = 1)
// 4 SSBOs (0..3 <= 8).

struct Layer2Vertex {
    vec4 posU;    // xyz=model pos, w=u
    vec4 normalV; // xyz=model normal, w=v
};

struct Layer2Instance {
    uvec4 drawMeta; // x=firstVertex, y=vertexCount, z=poseId, w=materialId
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

layout(location = 0) flat out uint v_VisWord;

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
    if (inst.meshMeta.y > 0u) {
        KineticInstance kin = b_Kinetics[inst.meshMeta.y - 1u];
        float phase = computeKineticPhase(kin);
        vec3 shifted = localPos - kin.localPos;
        localPos = rotateAroundAxis(shifted, normalize(kin.rotAxis), phase) + kin.localPos;
    }

    PoseTransform pose = b_Poses[inst.drawMeta.z];
    vec3 camRel = vec3(
        dot(pose.currRow0, vec4(localPos, 1.0)),
        dot(pose.currRow1, vec4(localPos, 1.0)),
        dot(pose.currRow2, vec4(localPos, 1.0))
    );
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    uint localTriId = (uint(gl_VertexID) - inst.drawMeta.x) / 3u;
    uint visCluster = (instIdx + 1u) & 0xFFFFFFu;
    v_VisWord = (visCluster << 8u) | ((localTriId & 0x7Fu) << 1u) | 1u;
}
