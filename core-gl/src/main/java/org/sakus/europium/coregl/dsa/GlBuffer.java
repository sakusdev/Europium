package org.sakus.europium.coregl.dsa;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;

import java.nio.ByteBuffer;

/**
 * Pure OpenGL 4.5/4.6 Direct State Access (DSA) immutable GPU buffer wrapper.
 * Zero bind-to-edit calls; uses {@code glCreateBuffers} and {@code glNamedBufferStorage}.
 */
public final class GlBuffer implements AutoCloseable {
    private final int id;
    private long sizeBytes;
    private int storageFlags;
    private boolean allocated;
    private boolean closed;

    public GlBuffer() {
        this.id = GL45C.glCreateBuffers();
        if (this.id == 0) {
            throw new IllegalStateException("glCreateBuffers returned 0");
        }
    }

    /**
     * Allocates immutable storage via {@code glNamedBufferStorage} with zero-initialized or uninitialized contents.
     * Forbids {@code GL_MAP_COHERENT_BIT} (SPEC §2.5).
     */
    public void allocateImmutable(long sizeBytes, int flags) {
        ensureOpen();
        if (allocated) {
            throw new IllegalStateException("GlBuffer storage is immutable and already allocated");
        }
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("sizeBytes must be > 0, got " + sizeBytes);
        }
        forbidCoherentBit(flags);
        GL45C.glNamedBufferStorage(id, sizeBytes, flags);
        this.sizeBytes = sizeBytes;
        this.storageFlags = flags;
        this.allocated = true;
    }

    /**
     * Allocates immutable storage initialized from {@code initialData}.
     * Forbids {@code GL_MAP_COHERENT_BIT} (SPEC §2.5).
     */
    public void allocateImmutable(ByteBuffer initialData, int flags) {
        ensureOpen();
        if (allocated) {
            throw new IllegalStateException("GlBuffer storage is immutable and already allocated");
        }
        if (initialData == null || initialData.remaining() <= 0) {
            throw new IllegalArgumentException("initialData must be non-null with remaining > 0");
        }
        forbidCoherentBit(flags);
        long size = initialData.remaining();
        GL45C.glNamedBufferStorage(id, initialData, flags);
        this.sizeBytes = size;
        this.storageFlags = flags;
        this.allocated = true;
    }

    /**
     * Init-only / dynamic-storage upload via {@code glNamedBufferSubData}.
     * Requires {@link GL44C#GL_DYNAMIC_STORAGE_BIT} on immutable storage.
     */
    public void subData(long offset, ByteBuffer data) {
        ensureAllocated();
        if ((storageFlags & GL44C.GL_DYNAMIC_STORAGE_BIT) == 0) {
            throw new IllegalStateException("glNamedBufferSubData requires GL_DYNAMIC_STORAGE_BIT");
        }
        if (data == null) {
            throw new IllegalArgumentException("data must not be null");
        }
        checkRange(offset, data.remaining());
        GL45C.glNamedBufferSubData(id, offset, data);
    }

    /**
     * Zero-alloc off-heap {@code glNamedBufferSubData}.
     * Requires {@link GL44C#GL_DYNAMIC_STORAGE_BIT} on immutable storage.
     */
    public void subData(long offset, long size, long dataPtr) {
        ensureAllocated();
        if ((storageFlags & GL44C.GL_DYNAMIC_STORAGE_BIT) == 0) {
            throw new IllegalStateException("glNamedBufferSubData requires GL_DYNAMIC_STORAGE_BIT");
        }
        checkRange(offset, size);
        GL45C.nglNamedBufferSubData(id, offset, size, dataPtr);
    }

    /**
     * GPU-to-GPU DMA copy via {@code glCopyNamedBufferSubData}.
     */
    public void copyFrom(GlBuffer src, long srcOffset, long dstOffset, long size) {
        ensureAllocated();
        if (src == null) {
            throw new IllegalArgumentException("src must not be null");
        }
        src.ensureAllocated();
        src.checkRange(srcOffset, size);
        checkRange(dstOffset, size);
        GL45C.glCopyNamedBufferSubData(src.id, id, srcOffset, dstOffset, size);
    }

    /**
     * Clears the entire buffer via {@code glClearNamedBufferData}.
     */
    public void clearData(int internalFormat, int format, int type, ByteBuffer clearValueOrNull) {
        ensureAllocated();
        GL45C.glClearNamedBufferData(id, internalFormat, format, type, clearValueOrNull);
    }

    /**
     * Zero-alloc clear of the entire buffer to zero via {@code glClearNamedBufferData(..., 0L)}.
     */
    public void clearZero(int internalFormat, int format, int type) {
        ensureAllocated();
        GL45C.nglClearNamedBufferData(id, internalFormat, format, type, 0L);
    }

    /**
     * Hints the GL driver that prior contents of this non-persistent buffer may be discarded.
     */
    public void invalidateData() {
        ensureAllocated();
        if ((storageFlags & GL44C.GL_MAP_PERSISTENT_BIT) != 0) {
            throw new IllegalStateException("Cannot invalidate persistently mapped buffer(" + id + ")");
        }
        GL43C.glInvalidateBufferData(id);
    }

    /**
     * Hints the GL driver that prior contents of {@code [offset, offset + length)} may be discarded.
     */
    public void invalidateSubData(long offset, long length) {
        ensureAllocated();
        if ((storageFlags & GL44C.GL_MAP_PERSISTENT_BIT) != 0) {
            throw new IllegalStateException("Cannot invalidate persistently mapped buffer(" + id + ")");
        }
        checkRange(offset, length);
        GL43C.glInvalidateBufferSubData(id, offset, length);
    }

    public void setLabel(String label) {
        ensureOpen();
        GlDebugLabels.labelBuffer(id, label);
    }

    public int id() {
        return id;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public int storageFlags() {
        return storageFlags;
    }

    public boolean isAllocated() {
        return allocated;
    }

    public boolean isClosed() {
        return closed;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GlBuffer(" + id + ") is already closed");
        }
    }

    private void ensureAllocated() {
        ensureOpen();
        if (!allocated) {
            throw new IllegalStateException("GlBuffer(" + id + ") storage is not allocated");
        }
    }

    private void checkRange(long offset, long length) {
        if (offset < 0 || length < 0 || offset + length > sizeBytes) {
            throw new IndexOutOfBoundsException(
                "Range [" + offset + ", " + (offset + length) + ") exceeds buffer size " + sizeBytes
            );
        }
    }

    private static void forbidCoherentBit(int flags) {
        if ((flags & GL44C.GL_MAP_COHERENT_BIT) != 0) {
            throw new IllegalArgumentException("GL_MAP_COHERENT_BIT is strictly forbidden (SPEC §2.5)");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL15C.glDeleteBuffers(id);
        }
    }
}
