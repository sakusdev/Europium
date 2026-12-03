#version 460 core
#include "include/common_structs.glsl"

// Reversed-Z -> Vanilla depth writeback composite fragment shader.
// Preserves vanilla sky color and vanilla depth 1.0 wherever revZ <= 0.0.

layout(binding = 0) uniform sampler2D u_HdrColor;
layout(binding = 1) uniform sampler2D u_RevDepth;

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;

#ifdef IRIS_SHADERPACK_POST_COMPOSITE
#include "shaderpack/post_composite.glsl"
#endif

void main() {
    ivec2 texDims = textureSize(u_RevDepth, 0);
    ivec2 pixel = clamp(ivec2(v_Uv * vec2(texDims)), ivec2(0), texDims - 1);
    float revZ = texelFetch(u_RevDepth, pixel, 0).r;
    if (revZ <= 0.0) {
        discard;
    }
    vec3 hdr = texelFetch(u_HdrColor, pixel, 0).rgb;
#ifdef IRIS_SHADERPACK_POST_COMPOSITE
    vec3 outRgb = irisPackPostProcess(u_HdrColor, u_RevDepth, v_Uv, pixel, texDims, revZ, hdr);
    o_Color = vec4(clamp(outRgb, vec3(0.0), vec3(1.0)), 1.0);
#else
    o_Color = vec4(hdr, 1.0);
#endif
    gl_FragDepth = clamp(1.0 - revZ, 0.0, 1.0);
}
