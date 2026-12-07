package org.sakus.europium.coregl.state;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

/**
 * Zero-allocation OpenGL state snapshot/restore guard for isolating renderer passes from vanilla/mod GL state.
 *
 * <p>Uses only pre-allocated primitive fields and fixed scratch arrays; performs zero heap allocations per frame.
 */
public final class VanillaGlStateGuard {
    private final int[] viewport = new int[4];
    private final int[] scissorBox = new int[4];
    private final int[] colorWriteMask = new int[4];

    private int drawFramebufferBinding;
    private int readFramebufferBinding;
    private boolean scissorTest;
    private int vertexArrayBinding;
    private int currentProgram;
    private int clipOrigin;
    private int clipDepthMode;
    private boolean depthTest;
    private boolean depthWriteMask;
    private int depthFunc;
    private boolean cullFace;
    private int cullFaceMode;
    private int frontFace;
    private boolean blend;
    private int blendSrcRgb;
    private int blendDstRgb;
    private int blendSrcAlpha;
    private int blendDstAlpha;
    private int activeTexture;
    private int arrayBufferBinding;
    private int elementArrayBufferBinding;
    private int drawIndirectBufferBinding;
    private int parameterBufferBinding;
    private int dispatchIndirectBufferBinding;
    private boolean framebufferSrgb;
    private final int[] samplerBindings = new int[GlStateTracker.MAX_TEXTURE_UNITS];
    private final GlPixelUnpackState.Snapshot pixelUnpackSnapshot = new GlPixelUnpackState.Snapshot();

    private boolean fastMode;
    private int fastFboId;
    private int fastWidth;
    private int fastHeight;
    private boolean captured;

    /**
     * Enters known-state fast vanilla guard mode with ZERO {@code glGet*} calls.
     */
    public void enterKnownVanillaState(GlStateTracker tracker, int vanillaFboId, int width, int height) {
        fastMode = true;
        fastFboId = vanillaFboId;
        fastWidth = width;
        fastHeight = height;
        captured = true;
        GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
        GL44C.nglBindSamplers(0, samplerBindings.length, 0L);
        GlPixelUnpackState.restoreDefaultUnpackState();
        if (tracker != null) {
            tracker.invalidateAll();
        }
    }

    /**
     * Captures the current GL state and invalidates {@code tracker} (if non-null) on frame entry.
     */
    public void capture(GlStateTracker tracker) {
        fastMode = false;
        drawFramebufferBinding = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        readFramebufferBinding = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, viewport);
        scissorTest = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        GL11C.glGetIntegerv(GL11C.GL_SCISSOR_BOX, scissorBox);
        vertexArrayBinding = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        currentProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        clipOrigin = GL11C.glGetInteger(GL45C.GL_CLIP_ORIGIN);
        clipDepthMode = GL11C.glGetInteger(GL45C.GL_CLIP_DEPTH_MODE);
        depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        depthWriteMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        cullFace = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        cullFaceMode = GL11C.glGetInteger(GL11C.GL_CULL_FACE_MODE);
        frontFace = GL11C.glGetInteger(GL11C.GL_FRONT_FACE);
        blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        blendSrcRgb = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_RGB);
        blendDstRgb = GL11C.glGetInteger(GL14C.GL_BLEND_DST_RGB);
        blendSrcAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_ALPHA);
        blendDstAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_DST_ALPHA);
        GL11C.glGetIntegerv(GL11C.GL_COLOR_WRITEMASK, colorWriteMask);
        activeTexture = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        arrayBufferBinding = GL11C.glGetInteger(GL15C.GL_ARRAY_BUFFER_BINDING);
        elementArrayBufferBinding = GL11C.glGetInteger(GL15C.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        drawIndirectBufferBinding = GL11C.glGetInteger(GL40C.GL_DRAW_INDIRECT_BUFFER_BINDING);
        parameterBufferBinding = GL11C.glGetInteger(GL46C.GL_PARAMETER_BUFFER_BINDING);
        dispatchIndirectBufferBinding = GL11C.glGetInteger(GL43C.GL_DISPATCH_INDIRECT_BUFFER_BINDING);
        framebufferSrgb = GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB);
        for (int i = 0; i < samplerBindings.length; i++) {
            samplerBindings[i] = GL30C.glGetIntegeri(GL33C.GL_SAMPLER_BINDING, i);
        }
        pixelUnpackSnapshot.capture();

        GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
        GL44C.nglBindSamplers(0, samplerBindings.length, 0L);
        GlPixelUnpackState.restoreDefaultUnpackState();
        captured = true;
        if (tracker != null) {
            tracker.invalidateAll();
        }
    }

    /**
     * Restores the previously captured GL state (or fast vanilla baseline) and invalidates {@code tracker} on exit.
     */
    public void restore(GlStateTracker tracker) {
        if (!captured) {
            throw new IllegalStateException("VanillaGlStateGuard.restore called before capture");
        }
        captured = false;

        if (fastMode) {
            fastMode = false;
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fastFboId);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fastFboId);
            GL11C.glViewport(0, 0, fastWidth, fastHeight);
            GL30C.glBindVertexArray(0);
            GL20C.glUseProgram(0);
            GL45C.glClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
            GL11C.glEnable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(true);
            GL11C.glDepthFunc(GL11C.GL_LEQUAL);
            GL11C.glEnable(GL11C.GL_CULL_FACE);
            GL11C.glCullFace(GL11C.GL_BACK);
            GL11C.glFrontFace(GL11C.GL_CCW);
            GL11C.glDisable(GL11C.GL_BLEND);
            GL11C.glColorMask(true, true, true, true);
            GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
            GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, 0);
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, 0);
            GL44C.nglBindSamplers(0, samplerBindings.length, 0L);
            GlPixelUnpackState.restoreDefaultUnpackState();
        } else {
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFramebufferBinding);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFramebufferBinding);
            GL11C.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            setCapability(GL11C.GL_SCISSOR_TEST, scissorTest);
            GL11C.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
            GL30C.glBindVertexArray(vertexArrayBinding);
            GL20C.glUseProgram(currentProgram);
            GL45C.glClipControl(clipOrigin, clipDepthMode);
            setCapability(GL11C.GL_DEPTH_TEST, depthTest);
            GL11C.glDepthMask(depthWriteMask);
            GL11C.glDepthFunc(depthFunc);
            setCapability(GL11C.GL_CULL_FACE, cullFace);
            GL11C.glCullFace(cullFaceMode);
            GL11C.glFrontFace(frontFace);
            setCapability(GL11C.GL_BLEND, blend);
            GL14C.glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
            GL11C.glColorMask(
                colorWriteMask[0] != 0,
                colorWriteMask[1] != 0,
                colorWriteMask[2] != 0,
                colorWriteMask[3] != 0
            );
            GL13C.glActiveTexture(activeTexture);
            GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, arrayBufferBinding);
            GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, elementArrayBufferBinding);
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, drawIndirectBufferBinding);
            GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, parameterBufferBinding);
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, dispatchIndirectBufferBinding);
            setCapability(GL30C.GL_FRAMEBUFFER_SRGB, framebufferSrgb);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer samplersBuf = stack.mallocInt(samplerBindings.length);
                samplersBuf.put(samplerBindings).flip();
                GL44C.glBindSamplers(0, samplersBuf);
            }
            pixelUnpackSnapshot.restore();
        }

        if (tracker != null) {
            tracker.invalidateAll();
        }
    }

    public void enter(GlStateTracker tracker) {
        capture(tracker);
    }

    public void exit(GlStateTracker tracker) {
        restore(tracker);
    }

    public boolean isCaptured() {
        return captured;
    }

    public int capturedClipOrigin() {
        return clipOrigin;
    }

    public int capturedClipDepthMode() {
        return clipDepthMode;
    }

    public int capturedDepthFunc() {
        return depthFunc;
    }

    private static void setCapability(int cap, boolean enabled) {
        if (enabled) {
            GL11C.glEnable(cap);
        } else {
            GL11C.glDisable(cap);
        }
    }
}
