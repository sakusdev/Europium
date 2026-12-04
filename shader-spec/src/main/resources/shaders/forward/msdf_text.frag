#version 460 core

layout(binding = 0) uniform sampler2D u_MsdfAtlas;

layout(location = 0) in vec2 v_Uv;
layout(location = 1) flat in vec4 v_Color;
layout(location = 2) flat in float v_PxRange;

layout(location = 0) out vec4 o_Color;

float median3(float r, float g, float b) {
    return max(min(r, g), min(max(r, g), b));
}

void main() {
    vec3 msd = texture(u_MsdfAtlas, v_Uv).rgb;
    float sd = median3(msd.r, msd.g, msd.b);
    vec2 unitRange = vec2(v_PxRange) / vec2(max(textureSize(u_MsdfAtlas, 0), ivec2(1)));
    vec2 screenTexSize = vec2(1.0) / max(fwidth(v_Uv), vec2(1e-5));
    float screenPxRange = max(0.5 * dot(unitRange, screenTexSize), 1.0);
    float screenPxDistance = screenPxRange * (sd - 0.5);
    float opacity = clamp(screenPxDistance + 0.5, 0.0, 1.0);
    if (opacity <= 0.002) {
        discard;
    }
    o_Color = vec4(v_Color.rgb, v_Color.a * opacity);
}
