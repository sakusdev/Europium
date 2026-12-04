#version 460 core

// Pass 8-2b: Fullscreen Weighted-Blended OIT Resolve onto HDR Color (SPEC §6 Pass 8)

layout(binding = 0) uniform sampler2D u_OitAccum;
layout(binding = 1) uniform sampler2D u_OitReveal;

layout(location = 0) in vec2 v_Uv;
layout(location = 0) out vec4 o_Color;

void main() {
    ivec2 px = ivec2(gl_FragCoord.xy);
    vec4 accum = texelFetch(u_OitAccum, px, 0);
    float reveal = texelFetch(u_OitReveal, px, 0).r;
    if (accum.a <= 1e-4) {
        discard;
    }
    vec3 avgColor = accum.rgb / max(accum.a, 1e-4);
    float alpha = clamp(1.0 - reveal, 0.0, 1.0);
    o_Color = vec4(avgColor * alpha, alpha);
}
