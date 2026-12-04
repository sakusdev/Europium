#version 460 core
#include "include/common_structs.glsl"

// Instanced MSDF text glyph batch vertex shader (SPEC §4.6, 1 SSBO <= 8).

struct MsdfGlyph {
    vec4 rect;           // x, y, w, h in pixels
    uint uvMinPacked;
    uint uvMaxPacked;
    uint colorAbgr;
    uint flagsAndPxRange;
};

layout(std430, binding = 0) readonly buffer MsdfGlyphBuffer {
    MsdfGlyph b_Glyphs[];
};

layout(location = 0) out vec2 v_Uv;
layout(location = 1) flat out vec4 v_Color;
layout(location = 2) flat out float v_PxRange;

const vec2 kCorner[6] = vec2[6](
    vec2(0.0, 0.0), vec2(1.0, 0.0), vec2(0.0, 1.0),
    vec2(0.0, 1.0), vec2(1.0, 0.0), vec2(1.0, 1.0)
);

void main() {
    MsdfGlyph g = b_Glyphs[uint(gl_InstanceID)];
    vec2 c = kCorner[uint(gl_VertexID) % 6u];
    vec2 px = g.rect.xy + c * g.rect.zw;
    vec2 res = max(u_Frame.jitterAndRes.zw, vec2(1.0));
    vec2 ndc = (px / res) * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);

    vec2 uv0 = vec2(float(g.uvMinPacked & 0xFFFFu), float(g.uvMinPacked >> 16u)) / 65535.0;
    vec2 uv1 = vec2(float(g.uvMaxPacked & 0xFFFFu), float(g.uvMaxPacked >> 16u)) / 65535.0;
    v_Uv = mix(uv0, uv1, c);

    uint col = g.colorAbgr;
    v_Color = vec4(
        float(col & 0xFFu) / 255.0,
        float((col >> 8u) & 0xFFu) / 255.0,
        float((col >> 16u) & 0xFFu) / 255.0,
        float((col >> 24u) & 0xFFu) / 255.0
    );
    v_PxRange = float(g.flagsAndPxRange & 0xFFFFu) / 256.0;
}
