package com.irisoptimize.coregl.state;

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

        assertTrue(tracker.bindImageTexture(7, 88, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F));
        assertFalse(tracker.bindImageTexture(7, 88, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F));
        assertEquals(1, backend.bindImageTextureCalls);

        tracker.invalidateAll();
        assertTrue(tracker.useProgram(11));
        assertTrue(tracker.bindSsboRange(0, 100, 64, 256));
        assertTrue(tracker.bindTextureUnit(15, 77));
        assertTrue(tracker.bindImageTexture(7, 88, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F));
        assertEquals(3, backend.useProgramCalls);
        assertEquals(2, backend.bindBufferRangeCalls);
        assertEquals(2, backend.bindTextureUnitCalls);
        assertEquals(2, backend.bindImageTextureCalls);
    }

    @Test
    void enforcesPassLocalBindingLimits() {
        GlStateTracker tracker = new GlStateTracker(new CountingBackend());
        assertThrows(IllegalArgumentException.class, () -> tracker.bindSsboBase(8, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindUboBase(4, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindTextureUnit(16, 1));
        assertThrows(IllegalArgumentException.class, () -> tracker.bindImageTexture(8, 1, 0, false, 0, 0, 0));
    }
}
