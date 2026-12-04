#version 460 core
#include "include/common_structs.glsl"

// Camera-facing billboard particle instanced draw (6 verts * aliveCount)
// 2 SSBOs (0..1 <= 8).

struct Particle {
    vec4  posAge;
    vec4  velMaxAge;
    uvec4 meta;
};

layout(std430, binding = 0) readonly buffer ParticleBuffer {
    Particle b_Particles[];
};

layout(std430, binding = 1) readonly buffer AliveParticleIndexBuffer {
    uint b_AliveIndices[];
};

layout(location = 0) out vec2 v_Uv;
layout(location = 1) flat out vec4 v_Color;

const vec2 kQuadOffsets[6] = vec2[6](
    vec2(-0.5, -0.5),
    vec2( 0.5, -0.5),
    vec2(-0.5,  0.5),
    vec2(-0.5,  0.5),
    vec2( 0.5, -0.5),
    vec2( 0.5,  0.5)
);

void main() {
    uint pIdx = b_AliveIndices[uint(gl_InstanceID)];
    Particle p = b_Particles[pIdx];
    vec2 corner = kQuadOffsets[uint(gl_VertexID) % 6u];

    // View right/up extracted from transpose of currViewProj upper-left rotational part
    vec3 right = normalize(vec3(u_Frame.currViewProj[0][0], u_Frame.currViewProj[1][0], u_Frame.currViewProj[2][0]));
    vec3 up = normalize(vec3(u_Frame.currViewProj[0][1], u_Frame.currViewProj[1][1], u_Frame.currViewProj[2][1]));
    float size = 0.14;
    vec3 camRel = p.posAge.xyz + (right * corner.x + up * corner.y) * size;
    gl_Position = u_Frame.currViewProj * vec4(camRel, 1.0);

    v_Uv = corner + 0.5;
    uint c = p.meta.y;
    v_Color = vec4(
        float(c & 0xFFu) / 255.0,
        float((c >> 8u) & 0xFFu) / 255.0,
        float((c >> 16u) & 0xFFu) / 255.0,
        float((c >> 24u) & 0xFFu) / 255.0
    );
}
