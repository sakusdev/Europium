#pragma once

// Single-source FP16 type aliasing (SPEC M7)
// The host compiler defines USE_FP16 only when GL_NV_gpu_shader5 or GL_AMD_gpu_shader_half_float is verified.
#ifdef USE_FP16
    #ifdef HAS_NV_GPU_SHADER5
        #extension GL_NV_gpu_shader5 : enable
    #elif defined(HAS_AMD_GPU_SHADER_HALF_FLOAT)
        #extension GL_AMD_gpu_shader_half_float : enable
    #endif
    #define fp16 float16_t
    #define fp16vec2 f16vec2
    #define fp16vec3 f16vec3
    #define fp16vec4 f16vec4
#else
    #define fp16 float
    #define fp16vec2 vec2
    #define fp16vec3 vec3
    #define fp16vec4 vec4
#endif
