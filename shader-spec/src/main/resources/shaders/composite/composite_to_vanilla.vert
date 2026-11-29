#version 460 core

// Fullscreen triangle vertex shader for Reversed-Z -> Vanilla depth writeback composite (empty VAO).

layout(location = 0) out vec2 v_Uv;

void main() {
    vec2 pos = vec2(
        (gl_VertexID == 1) ? 3.0 : -1.0,
        (gl_VertexID == 2) ? 3.0 : -1.0
    );
    v_Uv = pos * 0.5 + 0.5;
    gl_Position = vec4(pos, 0.0, 1.0);
}
