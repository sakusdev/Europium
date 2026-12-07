package org.sakus.europium.coregl.dsa;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Pure OpenGL 4.5/4.6 Direct State Access (DSA) framebuffer wrapper.
 * Zero bind-to-edit calls and zero per-frame heap allocations for clears/draw-buffer setup.
 */
public final class GlFramebuffer implements AutoCloseable {
    private static final int MAX_DRAW_BUFFERS = 8;

    private final int id;
    private final FloatBuffer clearFloatScratch;
    private final IntBuffer clearIntScratch;
    private final IntBuffer drawBuffersScratch;
    private final IntBuffer invalidateScratch;
    private boolean closed;

    public GlFramebuffer() {
        this.id = GL45C.glCreateFramebuffers();
        if (this.id == 0) {
            throw new IllegalStateException("glCreateFramebuffers returned 0");
        }
        this.clearFloatScratch = MemoryUtil.memAllocFloat(4);
        this.clearIntScratch = MemoryUtil.memAllocInt(4);
        this.drawBuffersScratch = MemoryUtil.memAllocInt(MAX_DRAW_BUFFERS);
        this.invalidateScratch = MemoryUtil.memAllocInt(MAX_DRAW_BUFFERS + 2);
    }

    public void attachTexture(int attachment, int textureId, int level) {
        ensureOpen();
        GL45C.glNamedFramebufferTexture(id, attachment, textureId, level);
    }

    public void attachTexture(int attachment, GlTexture2D texture, int level) {
        if (texture == null) {
            throw new IllegalArgumentException("texture must not be null");
        }
        attachTexture(attachment, texture.id(), level);
    }

    public void setDrawBuffer(int drawBuffer) {
        ensureOpen();
        GL45C.glNamedFramebufferDrawBuffer(id, drawBuffer);
    }

    public void setDrawBuffers(int... drawBuffers) {
        ensureOpen();
        if (drawBuffers == null || drawBuffers.length == 0 || drawBuffers.length > MAX_DRAW_BUFFERS) {
            throw new IllegalArgumentException("drawBuffers count must be in [1, " + MAX_DRAW_BUFFERS + "]");
        }
        drawBuffersScratch.clear();
        drawBuffersScratch.put(drawBuffers);
        drawBuffersScratch.flip();
        GL45C.glNamedFramebufferDrawBuffers(id, drawBuffersScratch);
    }

    public void clearColorFloat(int drawBufferIndex, float r, float g, float b, float a) {
        ensureOpen();
        clearFloatScratch.put(0, r);
        clearFloatScratch.put(1, g);
        clearFloatScratch.put(2, b);
        clearFloatScratch.put(3, a);
        clearFloatScratch.position(0).limit(4);
        GL45C.glClearNamedFramebufferfv(id, GL11C.GL_COLOR, drawBufferIndex, clearFloatScratch);
    }

    public void clearColorUInt(int drawBufferIndex, int r, int g, int b, int a) {
        ensureOpen();
        clearIntScratch.put(0, r);
        clearIntScratch.put(1, g);
        clearIntScratch.put(2, b);
        clearIntScratch.put(3, a);
        clearIntScratch.position(0).limit(4);
        GL45C.glClearNamedFramebufferuiv(id, GL11C.GL_COLOR, drawBufferIndex, clearIntScratch);
    }

    public void clearDepth(float depth) {
        ensureOpen();
        clearFloatScratch.put(0, depth);
        clearFloatScratch.position(0).limit(1);
        GL45C.glClearNamedFramebufferfv(id, GL11C.GL_DEPTH, 0, clearFloatScratch);
    }

    public void invalidateAttachment(int attachment) {
        ensureOpen();
        invalidateScratch.put(0, attachment);
        invalidateScratch.position(0).limit(1);
        GL45C.glInvalidateNamedFramebufferData(id, invalidateScratch);
    }

    public void invalidateAttachments(int... attachments) {
        if (attachments == null) {
            throw new IllegalArgumentException("attachments must not be null");
        }
        invalidateAttachments(attachments, attachments.length);
    }

    public void invalidateAttachments(int[] attachments, int count) {
        ensureOpen();
        if (attachments == null || count <= 0 || count > attachments.length || count > invalidateScratch.capacity()) {
            throw new IllegalArgumentException(
                "attachments count must be in [1, " + invalidateScratch.capacity() + "], got " + count
            );
        }
        invalidateScratch.clear();
        invalidateScratch.put(attachments, 0, count);
        invalidateScratch.flip();
        GL45C.glInvalidateNamedFramebufferData(id, invalidateScratch);
    }

    public void setLabel(String label) {
        ensureOpen();
        GlDebugLabels.labelFramebuffer(id, label);
    }

    public int checkStatus() {
        ensureOpen();
        return GL45C.glCheckNamedFramebufferStatus(id, GL30C.GL_FRAMEBUFFER);
    }

    public boolean isComplete() {
        return checkStatus() == GL30C.GL_FRAMEBUFFER_COMPLETE;
    }

    public void assertComplete() {
        int status = checkStatus();
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException(
                "Framebuffer(" + id + ") incomplete: 0x" + Integer.toHexString(status)
            );
        }
    }

    public int id() {
        return id;
    }

    public boolean isClosed() {
        return closed;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GlFramebuffer(" + id + ") is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL30C.glDeleteFramebuffers(id);
            MemoryUtil.memFree(clearFloatScratch);
            MemoryUtil.memFree(clearIntScratch);
            MemoryUtil.memFree(drawBuffersScratch);
            MemoryUtil.memFree(invalidateScratch);
        }
    }
}
