#version 460 core

// Dirty-GUI Cache fullscreen blit shader (SPEC §4.6).

layout(binding = 0) uniform sampler2D u_CachedGuiTex;

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;

void main() {
    vec4 gui = textureLod(u_CachedGuiTex, v_Uv, 0.0);
    if (gui.a <= 0.002) {
        discard;
    }
    o_Color = gui;
}
