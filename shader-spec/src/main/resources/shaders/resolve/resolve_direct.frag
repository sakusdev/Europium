#version 460 core
#include "include/fp16_types.glsl"
#include "include/common_structs.glsl"

// Fused Direct Fragment Visibility Resolve + Vanilla Depth Writeback (SPEC §4.2, §4.3, C4, C5).
// Eliminates intermediate HDR image write/readback when no multi-pixel post_composite pass is needed.

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;

#include "include/resolve_common.glsl"

void main() {
    ivec2 dims = textureSize(u_DepthBuffer, 0);
    ivec2 pixel = clamp(ivec2(gl_FragCoord.xy), ivec2(0), dims - 1);
    float depth = texelFetch(u_DepthBuffer, pixel, 0).r;
    if (depth <= 0.0) {
        discard;
    }
    vec3 finalRgb = resolveVisiblePixel(pixel, dims, depth);
    o_Color = vec4(clamp(finalRgb, vec3(0.0), vec3(1.0)), 1.0);
    gl_FragDepth = clamp(1.0 - depth, 0.0, 1.0);
}
