package org.sakus.europium.coregl.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL45C;

import static org.junit.jupiter.api.Assertions.*;

class GlStateTrackerTest {

    private static final class CountingBackend implements GlStateTracker.Backend {
        int useProgramCalls;
        int bindVaoCalls;
        int bindFboCalls;
        int clipControlCalls;
        int capabilityCalls;
        int depthMaskCalls;
        int depthFuncCalls;
        int bindBufferBaseCalls;
        int bindBufferRangeCalls;
        int bindTextureUnitCalls;
        int bindImageTextureCalls;
        int bindSamplerCalls;
        int bindBuffersBaseCalls;
        int bindTexturesCalls;
        int bindSamplersCalls;

        @Override
        public void useProgram(int program) {
            useProgramCalls++;
        }

        @Override
        public void bindVertexArray(int vao) {
            bindVaoCalls++;
        }

        @Override
        public void bindFramebuffer(int target, int fbo) {
            bindFboCalls++;
        }

        @Override
        public void clipControl(int origin, int depthMode) {
            clipControlCalls++;
        }

        @Override
        public void setCapability(int cap, boolean enabled) {
            capabilityCalls++;
        }

        @Override
        public void depthMask(boolean flag) {
            depthMaskCalls++;
        }

        @Override
        public void depthFunc(int func) {
            depthFuncCalls++;
        }

        @Override
        public void bindBufferBase(int target, int index, int buffer) {
            bindBufferBaseCalls++;
        }

        @Override
        public void bindBufferRange(int target, int index, int buffer, long offset, long size) {
            bindBufferRangeCalls++;
        }

        @Override
        public void bindTextureUnit(int unit, int texture) {
            bindTextureUnitCalls++;
        }

        @Override
        public void bindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) {
            bindImageTextureCalls++;
        }

        @Override
        public void bindSampler(int unit, int sampler) {
            bindSamplerCalls++;
        }

        @Override
        public void bindBuffersBase(int target, int first, int[] buffers, int count) {
            bindBuffersBaseCalls++;
        }

        @Override
        public void bindTextures(int first, int[] textures, int count) {
            bindTexturesCalls++;
        }

        @Override
        public void bindSamplers(int first, int[] samplers, int count) {
            bindSamplersCalls++;
        }
    }

    @Test
    void filtersRedundantStateChangesAndResetsOnInvalidateAll() {
        CountingBackend backend = new CountingBackend();
        GlStateTracker tracker = new GlStateTracker(backend);

        assertTrue(tracker.useProgram(10));
        assertFalse(tracker.useProgram(10));
        assertTrue(tracker.useProgram(11));
        assertEquals(2, backend.useProgramCalls);

        assertTrue(tracker.bindVertexArray(5));
        assertFalse(tracker.bindVertexArray(5));
        assertEquals(1, backend.bindVaoCalls);

        assertTrue(tracker.bindFramebuffer(3));
        assertFalse(tracker.bindDrawFramebuffer(3));
        assertFalse(tracker.bindReadFramebuffer(3));
        assertTrue(tracker.bindDrawFramebuffer(4));
        assertEquals(2, backend.bindFboCalls);

        assertTrue(tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE));
        assertFalse(tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE));
        assertEquals(1, backend.clipControlCalls);

        assertTrue(tracker.setDepthTest(true));
        assertFalse(tracker.setDepthTest(true));
        assertTrue(tracker.setCullFace(false));
        assertFalse(tracker.setCullFace(false));
        assertTrue(tracker.setBlend(false));
        assertFalse(tracker.setBlend(false));
        assertEquals(3, backend.capabilityCalls);

        assertTrue(tracker.setDepthMask(true));
        assertFalse(tracker.setDepthMask(true));
        assertEquals(1, backend.depthMaskCalls);

        assertTrue(tracker.setDepthFunc(GL11C.GL_GREATER));
        assertFalse(tracker.setDepthFunc(GL11C.GL_GREATER));
        assertEquals(1, backend.depthFuncCalls);

        assertTrue(tracker.bindSsboBase(0, 100));
        assertFalse(tracker.bindSsboBase(0, 100));
        assertTrue(tracker.bindSsboRange(0, 100, 64, 256));
        assertFalse(tracker.bindSsboRange(0, 100, 64, 256));
        assertEquals(1, backend.bindBufferBaseCalls);
        assertEquals(1, backend.bindBufferRangeCalls);

        assertTrue(tracker.bindUboBase(0, 200));
        assertFalse(tracker.bindUboBase(0, 200));
        assertEquals(2, backend.bindBufferBaseCalls);

        assertTrue(tracker.bindTextureUnit(15, 77));
        assertFalse(tracker.bindTextureUnit(15, 77));
        assertEquals(1, backend.bindTextureUnitCalls);

        assertTrue(tracker.bindSampler(4, 333));
        assertFalse(tracker.bindSampler(4, 333));
        assertEquals(1, backend.bindSamplerCalls);

        int[] multiSsbos = {10, 11, 12};
        assertTrue(tracker.bindSsboBases(1, multiSsbos, 3));
        assertFalse(tracker.bindSsboBases(1, multiSsbos, 3));
        assertEquals(11, tracker.activeSsbo(2));
        assertEquals(1, backend.bindBuffersBaseCalls);

        int[] multiTextures = {51, 52};
        assertTrue(tracker.bindTextureUnits(2, multiTextures, 2));
        assertFalse(tracker.bindTextureUnits(2, multiTextures, 2));
        assertEquals(52, tracker.activeTexture(3));
        assertEquals(1, backend.bindTexturesCalls);

        int[] multiSamplers = {71, 72};
        assertTrue(tracker.bindSamplers(2, multiSamplers, 2));
        assertFalse(tracker.bindSamplers(2, multiSamplers, 2));
        assertEquals(72, tracker.activeSampler(3));
        assertEquals(1, backend.bindSamplersCalls);

        assertTrue(tracker.bindImageTexture(7, 88, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F));
        assertFalse(tracker.bindImageTexture(7, 88, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F));
        assertEquals(1, backend.bindImageTextureCalls);

        tracker.invalidateAll();
        assertTrue(tracker.useProgram(11));
        assertTrue(tracker.bindSsboRange(0, 100, 64, 256));
        assertTrue(tracker.bindTextureUnit(15, 77));
        assertTrue(tracker.bindSampler(4, 333));
        assertTrue(tracker.bindSsboBases(1, multiSsbos, 3));
        assertTrue(tracker.bindTextureUnits(2, multiTextures, 2));
        assertTrue(tracker.bindSamplers(2, multiSamplers, 2));
        assertTrue(tracker.bindImageTexture(7, 88, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F));
        assertEquals(3, backend.useProgramCalls);
        assertEquals(2, backend.bindBufferRangeCalls);
        assertEquals(2, backend.bindTextureUnitCalls);
        assertEquals(2, backend.bindSamplerCalls);
        assertEquals(2, backend.bindBuffersBaseCalls);
        assertEquals(2, backend.bindTexturesCalls);
        assertEquals(2, backend.bindSamplersCalls);
        assertEquals(2, backend.bindImageTextureCalls);
    }

    @Test
    void enforcesPassLocalBindingLimits() {
        GlStateTracker tracker = new GlStateTracker(new CountingBackend());
        assertThrows(IllegalArgumentException.class, () -> tracker.bindSsboBase(8, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindUboBase(4, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindTextureUnit(16, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindSampler(16, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindImageTexture(8, 1, 0, false, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindSsboBases(6, new int[]{1, 2, 3}, 3));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindTextureUnits(15, new int[]{1, 2}, 2));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindSamplers(15, new int[]{1, 2}, 2));
    }
}
