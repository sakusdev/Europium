package org.sakus.europium.coregl;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.KHRShaderSubgroup;

/**
 * Probes optional modern OpenGL 4.6 Core and vendor/KHR/ARB extensions from the active context
 * for capability diagnostics and optional fast-path selection.
 */
public record GlOptionalCapabilities(
    boolean hasBindlessTexture,
    boolean hasSubgroupComputeArithmetic,
    int subgroupSize,
    boolean hasFp16Amd,
    boolean hasFp16Nv,
    boolean hasMeshShaderExt,
    boolean hasMeshShaderNv,
    boolean hasSpirv,
    int numProgramBinaryFormats,
    float maxAnisotropy
) {
    /**
     * Queries optional capabilities from the current thread's active OpenGL context.
     */
    public static GlOptionalCapabilities queryFromCurrentContext() {
        GLCapabilities caps = GL.getCapabilities();
        boolean bindless = caps.GL_ARB_bindless_texture;
        boolean subgroupComputeArithmetic = false;
        int subgroupSize = 0;
        if (caps.GL_KHR_shader_subgroup) {
            int supportedStages = GL11C.glGetInteger(KHRShaderSubgroup.GL_SUBGROUP_SUPPORTED_STAGES_KHR);
            int supportedFeatures = GL11C.glGetInteger(KHRShaderSubgroup.GL_SUBGROUP_SUPPORTED_FEATURES_KHR);
            subgroupComputeArithmetic = (supportedStages & GL43C.GL_COMPUTE_SHADER_BIT) != 0
                && (supportedFeatures & KHRShaderSubgroup.GL_SUBGROUP_FEATURE_ARITHMETIC_BIT_KHR) != 0;
            subgroupSize = GL11C.glGetInteger(KHRShaderSubgroup.GL_SUBGROUP_SIZE_KHR);
        }
        boolean fp16Amd = caps.GL_AMD_gpu_shader_half_float;
        boolean fp16Nv = caps.GL_NV_gpu_shader5;
        boolean meshExt = hasExtension("GL_EXT_mesh_shader");
        boolean meshNv = caps.GL_NV_mesh_shader;
        boolean spirv = caps.OpenGL46 || caps.GL_ARB_gl_spirv;
        int numProgramBinaryFormats = GL11C.glGetInteger(GL41C.GL_NUM_PROGRAM_BINARY_FORMATS);
        float maxAnisotropy = Math.max(1.0f, GL11C.glGetFloat(GL46C.GL_MAX_TEXTURE_MAX_ANISOTROPY));

        return new GlOptionalCapabilities(
            bindless,
            subgroupComputeArithmetic,
            subgroupSize,
            fp16Amd,
            fp16Nv,
            meshExt,
            meshNv,
            spirv,
            numProgramBinaryFormats,
            maxAnisotropy
        );
    }

    public boolean hasFp16() {
        return hasFp16Amd || hasFp16Nv;
    }

    public boolean hasAnyMeshShader() {
        return hasMeshShaderExt || hasMeshShaderNv;
    }

    public String summary() {
        return "bindless=" + hasBindlessTexture
            + ", subgroupArith=" + hasSubgroupComputeArithmetic
            + "(size=" + subgroupSize + ")"
            + ", fp16=" + hasFp16()
            + "(amd=" + hasFp16Amd + ",nv=" + hasFp16Nv + ")"
            + ", meshShader=" + hasAnyMeshShader()
            + "(ext=" + hasMeshShaderExt + ",nv=" + hasMeshShaderNv + ")"
            + ", spirv=" + hasSpirv
            + ", programBinaryFormats=" + numProgramBinaryFormats
            + ", maxAniso=" + maxAnisotropy;
    }

    private static boolean hasExtension(String extensionName) {
        int count = GL11C.glGetInteger(GL30C.GL_NUM_EXTENSIONS);
        for (int i = 0; i < count; i++) {
            if (extensionName.equals(GL30C.glGetStringi(GL11C.GL_EXTENSIONS, i))) {
                return true;
            }
        }
        return false;
    }
}
