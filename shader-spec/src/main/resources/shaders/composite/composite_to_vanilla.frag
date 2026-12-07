#version 460 core
#include "include/common_structs.glsl"
#include "include/godrays_common.glsl"

// Reversed-Z -> Vanilla depth writeback composite fragment shader.
// Preserves vanilla sky when skyWriteMode == 0.0, supports standalone clipmaps (skyWriteMode == 0.25),
// and writes custom sky/clouds + godrays + gl_FragDepth = 1.0 when skyWriteMode >= 0.75.

layout(binding = 0) uniform sampler2D u_HdrColor;
layout(binding = 1) uniform sampler2D u_RevDepth;

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;

#ifdef IRIS_SHADERPACK_POST_COMPOSITE
#include "shaderpack/post_composite.glsl"
#endif

#ifndef IRIS_PACK_GODRAY_STRENGTH
#define IRIS_PACK_GODRAY_STRENGTH 0.36
#endif

vec3 compositeLinearToSrgb(vec3 c) {
    vec3 clamped = clamp(c, vec3(0.0), vec3(1.0));
    return mix(clamped * 12.92, 1.055 * pow(clamped, vec3(1.0 / 2.4)) - 0.055, greaterThan(clamped, vec3(0.0031308)));
}

void main() {
    ivec2 texDims = textureSize(u_RevDepth, 0);
    ivec2 pixel = clamp(ivec2(v_Uv * vec2(texDims)), ivec2(0), texDims - 1);
    float revZ = texelFetch(u_RevDepth, pixel, 0).r;
    bool isSky = (revZ <= 0.0);
    float skyMode = u_Env.featureFlags.x;

    if (isSky && skyMode < 0.1) {
        discard;
    }

    vec3 hdr = texelFetch(u_HdrColor, pixel, 0).rgb;
    if (isSky && skyMode < 0.5 && dot(hdr, hdr) <= 1e-8) {
        discard;
    }

    if (skyMode >= 0.75) {
        hdr += computeScreenSpaceGodrays(u_RevDepth, v_Uv, pixel, float(IRIS_PACK_GODRAY_STRENGTH), u_Env.sunColorAndDayTime.rgb);
    }

#ifdef IRIS_SHADERPACK_POST_COMPOSITE
    vec3 outRgb = irisPackPostProcess(u_HdrColor, u_RevDepth, v_Uv, pixel, texDims, revZ, hdr);
    o_Color = vec4(clamp(outRgb, vec3(0.0), vec3(1.0)), 1.0);
#else
    if (skyMode >= 0.75 && skyMode < 1.5) {
        vec3 mapped = max(hdr, vec3(0.0));
        mapped = (mapped / (mapped + vec3(0.85))) * 1.18;
        o_Color = vec4(compositeLinearToSrgb(mapped), 1.0);
    } else {
        o_Color = vec4(clamp(hdr, vec3(0.0), vec3(1.0)), 1.0);
    }
#endif
    gl_FragDepth = isSky ? 1.0 : clamp(1.0 - revZ, 0.0, 1.0);
}
