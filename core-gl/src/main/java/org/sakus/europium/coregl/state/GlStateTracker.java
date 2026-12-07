package org.sakus.europium.coregl.state;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * Zero-allocation OpenGL state tracker and redundant-call filter.
 *
 * <p>Enforces pass-local binding limits (SPEC §7.2): 8 SSBO bindings, 4 UBO bindings,
 * 16 texture units, and 8 image units.
 */
public final class GlStateTracker {
    public static final int MAX_SSBO_BINDINGS = 8;
    public static final int MAX_UBO_BINDINGS = 4;
    public static final int MAX_TEXTURE_UNITS = 16;
    public static final int MAX_IMAGE_UNITS = 8;

    private static final int UNKNOWN = -1;
    private static final int BOOL_FALSE = 0;
    private static final int BOOL_TRUE = 1;

    public interface Backend {
        void useProgram(int program);

        void bindVertexArray(int vao);

        void bindFramebuffer(int target, int fbo);

        void clipControl(int origin, int depthMode);

        void setCapability(int cap, boolean enabled);

        void depthMask(boolean flag);

        void depthFunc(int func);

        void bindBufferBase(int target, int index, int buffer);

        void bindBufferRange(int target, int index, int buffer, long offset, long size);

        void bindTextureUnit(int unit, int texture);

        void bindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format);

        default void bindSampler(int unit, int sampler) {
        }

        default void bindBuffersBase(int target, int first, int[] buffers, int count) {
            for (int i = 0; i < count; i++) {
                bindBufferBase(target, first + i, buffers[i]);
            }
        }

        default void bindTextures(int first, int[] textures, int count) {
            for (int i = 0; i < count; i++) {
                bindTextureUnit(first + i, textures[i]);
            }
        }

        default void bindSamplers(int first, int[] samplers, int count) {
            for (int i = 0; i < count; i++) {
                bindSampler(first + i, samplers[i]);
            }
        }
    }

    private static final Backend GL46_BACKEND = new Backend() {
        @Override
        public void useProgram(int program) {
            GL20C.glUseProgram(program);
        }

        @Override
        public void bindVertexArray(int vao) {
            GL30C.glBindVertexArray(vao);
        }

        @Override
        public void bindFramebuffer(int target, int fbo) {
            GL30C.glBindFramebuffer(target, fbo);
        }

        @Override
        public void clipControl(int origin, int depthMode) {
            GL45C.glClipControl(origin, depthMode);
        }

        @Override
        public void setCapability(int cap, boolean enabled) {
            if (enabled) {
                GL11C.glEnable(cap);
            } else {
                GL11C.glDisable(cap);
            }
        }

        @Override
        public void depthMask(boolean flag) {
            GL11C.glDepthMask(flag);
        }

        @Override
        public void depthFunc(int func) {
            GL11C.glDepthFunc(func);
        }

        @Override
        public void bindBufferBase(int target, int index, int buffer) {
            GL30C.glBindBufferBase(target, index, buffer);
        }

        @Override
        public void bindBufferRange(int target, int index, int buffer, long offset, long size) {
            GL30C.glBindBufferRange(target, index, buffer, offset, size);
        }

        @Override
        public void bindTextureUnit(int unit, int texture) {
            GL45C.glBindTextureUnit(unit, texture);
        }

        @Override
        public void bindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) {
            GL42C.glBindImageTexture(unit, texture, level, layered, layer, access, format);
        }

        @Override
        public void bindSampler(int unit, int sampler) {
            GL33C.glBindSampler(unit, sampler);
        }

        @Override
        public void bindBuffersBase(int target, int first, int[] buffers, int count) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer buf = stack.mallocInt(count);
                buf.put(buffers, 0, count).flip();
                GL44C.glBindBuffersBase(target, first, buf);
            }
        }

        @Override
        public void bindTextures(int first, int[] textures, int count) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer buf = stack.mallocInt(count);
                buf.put(textures, 0, count).flip();
                GL44C.glBindTextures(first, buf);
            }
        }

        @Override
        public void bindSamplers(int first, int[] samplers, int count) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer buf = stack.mallocInt(count);
                buf.put(samplers, 0, count).flip();
                GL44C.glBindSamplers(first, buf);
            }
        }
    };

    private final Backend backend;

    private int program;
    private int vao;
    private int drawFbo;
    private int readFbo;
    private int clipOrigin;
    private int clipDepthMode;
    private int depthTest;
    private int depthMask;
    private int depthFunc;
    private int cullFace;
    private int blend;

    private final int[] ssboHandles = new int[MAX_SSBO_BINDINGS];
    private final long[] ssboOffsets = new long[MAX_SSBO_BINDINGS];
    private final long[] ssboSizes = new long[MAX_SSBO_BINDINGS];

    private final int[] uboHandles = new int[MAX_UBO_BINDINGS];
    private final long[] uboOffsets = new long[MAX_UBO_BINDINGS];
    private final long[] uboSizes = new long[MAX_UBO_BINDINGS];

    private final int[] textureUnits = new int[MAX_TEXTURE_UNITS];
    private final int[] samplerUnits = new int[MAX_TEXTURE_UNITS];

    private final int[] imageHandles = new int[MAX_IMAGE_UNITS];
    private final int[] imageLevels = new int[MAX_IMAGE_UNITS];
    private final boolean[] imageLayered = new boolean[MAX_IMAGE_UNITS];
    private final int[] imageLayers = new int[MAX_IMAGE_UNITS];
    private final int[] imageAccess = new int[MAX_IMAGE_UNITS];
    private final int[] imageFormats = new int[MAX_IMAGE_UNITS];

    public GlStateTracker() {
        this(GL46_BACKEND);
    }

    public GlStateTracker(Backend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
        invalidateAll();
    }

    /**
     * Marks all cached GL state as unknown. Must be called on frame entry after external/vanilla draws.
     */
    public void invalidateAll() {
        program = UNKNOWN;
        vao = UNKNOWN;
        drawFbo = UNKNOWN;
        readFbo = UNKNOWN;
        clipOrigin = UNKNOWN;
        clipDepthMode = UNKNOWN;
        depthTest = UNKNOWN;
        depthMask = UNKNOWN;
        depthFunc = UNKNOWN;
        cullFace = UNKNOWN;
        blend = UNKNOWN;

        Arrays.fill(ssboHandles, UNKNOWN);
        Arrays.fill(ssboOffsets, -1L);
        Arrays.fill(ssboSizes, -1L);

        Arrays.fill(uboHandles, UNKNOWN);
        Arrays.fill(uboOffsets, -1L);
        Arrays.fill(uboSizes, -1L);

        Arrays.fill(textureUnits, UNKNOWN);
        Arrays.fill(samplerUnits, UNKNOWN);

        Arrays.fill(imageHandles, UNKNOWN);
        Arrays.fill(imageLevels, UNKNOWN);
        Arrays.fill(imageLayered, false);
        Arrays.fill(imageLayers, UNKNOWN);
        Arrays.fill(imageAccess, UNKNOWN);
        Arrays.fill(imageFormats, UNKNOWN);
    }

    public boolean useProgram(int nextProgram) {
        if (program == nextProgram) {
            return false;
        }
        program = nextProgram;
        backend.useProgram(nextProgram);
        return true;
    }

    public boolean bindVertexArray(int nextVao) {
        if (vao == nextVao) {
            return false;
        }
        vao = nextVao;
        backend.bindVertexArray(nextVao);
        return true;
    }

    public boolean bindFramebuffer(int fbo) {
        if (drawFbo == fbo && readFbo == fbo) {
            return false;
        }
        drawFbo = fbo;
        readFbo = fbo;
        backend.bindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        return true;
    }

    public boolean bindDrawFramebuffer(int fbo) {
        if (drawFbo == fbo) {
            return false;
        }
        drawFbo = fbo;
        backend.bindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
        return true;
    }

    public boolean bindReadFramebuffer(int fbo) {
        if (readFbo == fbo) {
            return false;
        }
        readFbo = fbo;
        backend.bindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fbo);
        return true;
    }

    public boolean setClipControl(int origin, int depthMode) {
        if (clipOrigin == origin && clipDepthMode == depthMode) {
            return false;
        }
        clipOrigin = origin;
        clipDepthMode = depthMode;
        backend.clipControl(origin, depthMode);
        return true;
    }

    public boolean setDepthTest(boolean enabled) {
        int encoded = enabled ? BOOL_TRUE : BOOL_FALSE;
        if (depthTest == encoded) {
            return false;
        }
        depthTest = encoded;
        backend.setCapability(GL11C.GL_DEPTH_TEST, enabled);
        return true;
    }

    public boolean setDepthMask(boolean enabled) {
        int encoded = enabled ? BOOL_TRUE : BOOL_FALSE;
        if (depthMask == encoded) {
            return false;
        }
        depthMask = encoded;
        backend.depthMask(enabled);
        return true;
    }

    public boolean setDepthFunc(int func) {
        if (depthFunc == func) {
            return false;
        }
        depthFunc = func;
        backend.depthFunc(func);
        return true;
    }

    public boolean setCullFace(boolean enabled) {
        int encoded = enabled ? BOOL_TRUE : BOOL_FALSE;
        if (cullFace == encoded) {
            return false;
        }
        cullFace = encoded;
        backend.setCapability(GL11C.GL_CULL_FACE, enabled);
        return true;
    }

    public boolean setBlend(boolean enabled) {
        int encoded = enabled ? BOOL_TRUE : BOOL_FALSE;
        if (blend == encoded) {
            return false;
        }
        blend = encoded;
        backend.setCapability(GL11C.GL_BLEND, enabled);
        return true;
    }

    public boolean bindSsboBase(int binding, int buffer) {
        return bindSsboRange(binding, buffer, 0L, -1L);
    }

    public boolean bindSsboRange(int binding, int buffer, long offset, long size) {
        checkRange(binding, MAX_SSBO_BINDINGS, "SSBO");
        if (ssboHandles[binding] == buffer && ssboOffsets[binding] == offset && ssboSizes[binding] == size) {
            return false;
        }
        ssboHandles[binding] = buffer;
        ssboOffsets[binding] = offset;
        ssboSizes[binding] = size;
        if (size <= 0L) {
            backend.bindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, binding, buffer);
        } else {
            backend.bindBufferRange(GL43C.GL_SHADER_STORAGE_BUFFER, binding, buffer, offset, size);
        }
        return true;
    }

    public boolean bindUboBase(int binding, int buffer) {
        return bindUboRange(binding, buffer, 0L, -1L);
    }

    public boolean bindUboRange(int binding, int buffer, long offset, long size) {
        checkRange(binding, MAX_UBO_BINDINGS, "UBO");
        if (uboHandles[binding] == buffer && uboOffsets[binding] == offset && uboSizes[binding] == size) {
            return false;
        }
        uboHandles[binding] = buffer;
        uboOffsets[binding] = offset;
        uboSizes[binding] = size;
        if (size <= 0L) {
            backend.bindBufferBase(GL31C.GL_UNIFORM_BUFFER, binding, buffer);
        } else {
            backend.bindBufferRange(GL31C.GL_UNIFORM_BUFFER, binding, buffer, offset, size);
        }
        return true;
    }

    public boolean bindTextureUnit(int unit, int texture) {
        checkRange(unit, MAX_TEXTURE_UNITS, "TextureUnit");
        if (textureUnits[unit] == texture) {
            return false;
        }
        textureUnits[unit] = texture;
        backend.bindTextureUnit(unit, texture);
        return true;
    }

    public boolean bindSampler(int unit, int sampler) {
        checkRange(unit, MAX_TEXTURE_UNITS, "SamplerUnit");
        if (samplerUnits[unit] == sampler) {
            return false;
        }
        samplerUnits[unit] = sampler;
        backend.bindSampler(unit, sampler);
        return true;
    }

    public boolean bindSsboBases(int first, int[] buffers, int count) {
        checkMultiRange(first, count, buffers != null ? buffers.length : 0, MAX_SSBO_BINDINGS, "SSBO");
        boolean changed = false;
        for (int i = 0; i < count; i++) {
            int idx = first + i;
            if (ssboHandles[idx] != buffers[i] || ssboOffsets[idx] != 0L || ssboSizes[idx] != -1L) {
                changed = true;
                break;
            }
        }
        if (!changed) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            int idx = first + i;
            ssboHandles[idx] = buffers[i];
            ssboOffsets[idx] = 0L;
            ssboSizes[idx] = -1L;
        }
        backend.bindBuffersBase(GL43C.GL_SHADER_STORAGE_BUFFER, first, buffers, count);
        return true;
    }

    public boolean bindTextureUnits(int first, int[] textures, int count) {
        checkMultiRange(first, count, textures != null ? textures.length : 0, MAX_TEXTURE_UNITS, "TextureUnit");
        boolean changed = false;
        for (int i = 0; i < count; i++) {
            if (textureUnits[first + i] != textures[i]) {
                changed = true;
                break;
            }
        }
        if (!changed) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            textureUnits[first + i] = textures[i];
        }
        backend.bindTextures(first, textures, count);
        return true;
    }

    public boolean bindSamplers(int first, int[] samplers, int count) {
        checkMultiRange(first, count, samplers != null ? samplers.length : 0, MAX_TEXTURE_UNITS, "SamplerUnit");
        boolean changed = false;
        for (int i = 0; i < count; i++) {
            if (samplerUnits[first + i] != samplers[i]) {
                changed = true;
                break;
            }
        }
        if (!changed) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            samplerUnits[first + i] = samplers[i];
        }
        backend.bindSamplers(first, samplers, count);
        return true;
    }

    public boolean bindImageTexture(
        int unit,
        int texture,
        int level,
        boolean layered,
        int layer,
        int access,
        int format
    ) {
        checkRange(unit, MAX_IMAGE_UNITS, "ImageUnit");
        if (imageHandles[unit] == texture
            && imageLevels[unit] == level
            && imageLayered[unit] == layered
            && imageLayers[unit] == layer
            && imageAccess[unit] == access
            && imageFormats[unit] == format) {
            return false;
        }
        imageHandles[unit] = texture;
        imageLevels[unit] = level;
        imageLayered[unit] = layered;
        imageLayers[unit] = layer;
        imageAccess[unit] = access;
        imageFormats[unit] = format;
        backend.bindImageTexture(unit, texture, level, layered, layer, access, format);
        return true;
    }

    public int activeProgram() {
        return program;
    }

    public int activeVao() {
        return vao;
    }

    public int activeDrawFbo() {
        return drawFbo;
    }

    public int activeReadFbo() {
        return readFbo;
    }

    public int activeClipOrigin() {
        return clipOrigin;
    }

    public int activeClipDepthMode() {
        return clipDepthMode;
    }

    public int activeDepthFunc() {
        return depthFunc;
    }

    public int activeSsbo(int binding) {
        checkRange(binding, MAX_SSBO_BINDINGS, "SSBO");
        return ssboHandles[binding];
    }

    public int activeUbo(int binding) {
        checkRange(binding, MAX_UBO_BINDINGS, "UBO");
        return uboHandles[binding];
    }

    public int activeTexture(int unit) {
        checkRange(unit, MAX_TEXTURE_UNITS, "TextureUnit");
        return textureUnits[unit];
    }

    public int activeSampler(int unit) {
        checkRange(unit, MAX_TEXTURE_UNITS, "SamplerUnit");
        return samplerUnits[unit];
    }

    public int activeImage(int unit) {
        checkRange(unit, MAX_IMAGE_UNITS, "ImageUnit");
        return imageHandles[unit];
    }

    private static void checkRange(int index, int maxExclusive, String label) {
        if (index < 0 || index >= maxExclusive) {
            throw new IllegalArgumentException(label + " index " + index + " out of range [0, " + maxExclusive + ")");
        }
    }

    private static void checkMultiRange(int first, int count, int arrayLen, int maxExclusive, String label) {
        if (count <= 0) {
            throw new IllegalArgumentException(label + " count must be > 0, got " + count);
        }
        if (arrayLen < count) {
            throw new IllegalArgumentException(label + " array length " + arrayLen + " < count " + count);
        }
        if (first < 0 || first + count > maxExclusive) {
            throw new IllegalArgumentException(
                label + " range [" + first + ", " + (first + count) + ") out of range [0, " + maxExclusive + ")"
            );
        }
    }
}
