#version 460 core

layout(location = 0) in vec2 v_Uv;
layout(location = 1) flat in vec4 v_Color;

layout(location = 0) out vec4 o_Color;

void main() {
    vec2 d = v_Uv - 0.5;
    if (dot(d, d) > 0.25) {
        discard;
    }
    o_Color = v_Color;
}
