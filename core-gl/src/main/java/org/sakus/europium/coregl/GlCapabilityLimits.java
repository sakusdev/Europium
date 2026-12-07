package org.sakus.europium.coregl;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.GL;

import java.util.ArrayList;
import java.util.List;

/**
 * Queries and validates mandatory OpenGL 4.6 Core limits and capabilities at startup (SPEC §7.2 / M4).
 */
public record GlCapabilityLimits(
    int glMajor,
    int glMinor,
    int maxShaderStorageBufferBindings,
    int maxVertexShaderStorageBlocks,
    int maxFragmentShaderStorageBlocks,
    int maxComputeShaderStorageBlocks,
    int maxComputeTextureImageUnits,
    long maxShaderStorageBlockSize,
    boolean hasDirectStateAccess,
    boolean hasBufferStorage,
    boolean hasMultiDrawIndirect,
    boolean hasIndirectParameters,
    boolean hasClipControl,
    boolean hasComputeShader
) {
    public static final int MIN_GL_MAJOR = 4;
    public static final int MIN_GL_MINOR = 6;
    public static final int MIN_SSBO_BINDINGS = 8;
    public static final int MIN_VERTEX_SSBO_BLOCKS = 8;
    public static final int MIN_FRAGMENT_SSBO_BLOCKS = 8;
    public static final int MIN_COMPUTE_SSBO_BLOCKS = 8;
    public static final int MIN_COMPUTE_TEXTURE_IMAGE_UNITS = 16;
    public static final long MIN_SSBO_BLOCK_SIZE_BYTES = 128L * 1024L * 1024L;

    public record ValidationResult(RendererFallbackState state, List<String> failureReasons) {
        public boolean passed() {
            return state == RendererFallbackState.ACTIVE_GL46;
        }
    }

    /**
     * Queries limits from the current thread's active OpenGL context.
     */
    public static GlCapabilityLimits queryFromCurrentContext() {
        GLCapabilities caps = GL.getCapabilities();
        int major = GL11C.glGetInteger(GL30C.GL_MAJOR_VERSION);
        int minor = GL11C.glGetInteger(GL30C.GL_MINOR_VERSION);
        int maxSsboBindings = GL11C.glGetInteger(GL43C.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS);
        int maxVertexSsbo = GL11C.glGetInteger(GL43C.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS);
        int maxFragmentSsbo = GL11C.glGetInteger(GL43C.GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS);
        int maxComputeSsbo = GL11C.glGetInteger(GL43C.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS);
        int maxComputeTexUnits = GL11C.glGetInteger(GL43C.GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS);
        long maxSsboSize = GL32C.glGetInteger64(GL43C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE);

        boolean hasDsa = caps.OpenGL45 || caps.GL_ARB_direct_state_access;
        boolean hasBufStorage = caps.OpenGL44 || caps.GL_ARB_buffer_storage;
        boolean hasMdi = caps.OpenGL43 || caps.GL_ARB_multi_draw_indirect;
        boolean hasIndirectParams = caps.OpenGL46 || caps.GL_ARB_indirect_parameters;
        boolean hasClipCtrl = caps.OpenGL45 || caps.GL_ARB_clip_control;
        boolean hasCompute = caps.OpenGL43 || caps.GL_ARB_compute_shader;

        return new GlCapabilityLimits(
            major,
            minor,
            maxSsboBindings,
            maxVertexSsbo,
            maxFragmentSsbo,
            maxComputeSsbo,
            maxComputeTexUnits,
            maxSsboSize,
            hasDsa,
            hasBufStorage,
            hasMdi,
            hasIndirectParams,
            hasClipCtrl,
            hasCompute
        );
    }

    /**
     * Validates all mandatory GL 4.6 Core limits and returns {@link RendererFallbackState#ACTIVE_GL46}
     * if satisfied, or {@link RendererFallbackState#FALLBACK_SODIUM} with detailed reasons otherwise.
     */
    public ValidationResult validate() {
        List<String> failures = new ArrayList<>();

        if (glMajor < MIN_GL_MAJOR || (glMajor == MIN_GL_MAJOR && glMinor < MIN_GL_MINOR)) {
            failures.add("OpenGL version " + glMajor + "." + glMinor + " < required 4.6");
        }
        if (maxShaderStorageBufferBindings < MIN_SSBO_BINDINGS) {
            failures.add("GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS=" + maxShaderStorageBufferBindings + " < " + MIN_SSBO_BINDINGS);
        }
        if (maxVertexShaderStorageBlocks < MIN_VERTEX_SSBO_BLOCKS) {
            failures.add("GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS=" + maxVertexShaderStorageBlocks + " < " + MIN_VERTEX_SSBO_BLOCKS);
        }
        if (maxFragmentShaderStorageBlocks < MIN_FRAGMENT_SSBO_BLOCKS) {
            failures.add("GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS=" + maxFragmentShaderStorageBlocks + " < " + MIN_FRAGMENT_SSBO_BLOCKS);
        }
        if (maxComputeShaderStorageBlocks < MIN_COMPUTE_SSBO_BLOCKS) {
            failures.add("GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS=" + maxComputeShaderStorageBlocks + " < " + MIN_COMPUTE_SSBO_BLOCKS);
        }
        if (maxComputeTextureImageUnits < MIN_COMPUTE_TEXTURE_IMAGE_UNITS) {
            failures.add("GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS=" + maxComputeTextureImageUnits + " < " + MIN_COMPUTE_TEXTURE_IMAGE_UNITS);
        }
        if (maxShaderStorageBlockSize < MIN_SSBO_BLOCK_SIZE_BYTES) {
            failures.add("GL_MAX_SHADER_STORAGE_BLOCK_SIZE=" + maxShaderStorageBlockSize + " < " + MIN_SSBO_BLOCK_SIZE_BYTES);
        }
        if (!hasDirectStateAccess) {
            failures.add("Missing Direct State Access (GL 4.5 / ARB_direct_state_access)");
        }
        if (!hasBufferStorage) {
            failures.add("Missing Buffer Storage (GL 4.4 / ARB_buffer_storage)");
        }
        if (!hasMultiDrawIndirect) {
            failures.add("Missing Multi-Draw Indirect (GL 4.3 / ARB_multi_draw_indirect)");
        }
        if (!hasIndirectParameters) {
            failures.add("Missing Indirect Parameters / GL_PARAMETER_BUFFER (GL 4.6 / ARB_indirect_parameters)");
        }
        if (!hasClipControl) {
            failures.add("Missing Clip Control for Reversed-Z (GL 4.5 / ARB_clip_control)");
        }
        if (!hasComputeShader) {
            failures.add("Missing Compute Shader support (GL 4.3 / ARB_compute_shader)");
        }

        RendererFallbackState state = failures.isEmpty()
            ? RendererFallbackState.ACTIVE_GL46
            : RendererFallbackState.FALLBACK_SODIUM;
        return new ValidationResult(state, List.copyOf(failures));
    }
}
