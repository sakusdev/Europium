#version 460 core

layout(location = 0) flat in uint v_VisWord;
layout(location = 0) out uint o_VisWord;

void main() {
    o_VisWord = v_VisWord;
}
