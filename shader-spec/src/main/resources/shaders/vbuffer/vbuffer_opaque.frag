#version 460 core

// Pass 3a V-Buffer Opaque Fragment Shader (SPEC §4.1 + C2)
// Writes exact 32-bit V-Buffer word directly to GL_R32UI with zero texture fetches.

layout(location = 0) flat in uint v_VisWord;
layout(location = 0) out uint o_VBuffer;

void main() {
    o_VBuffer = v_VisWord;
}
