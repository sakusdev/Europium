package org.sakus.europium.coregl.buffer;

import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Triple-buffered (configurable frames-in-flight) explicit-flush persistent mapped ring buffer.
 *
 * <p>Follows SPEC §2.5 strictly:
 * <ul>
 *   <li>Storage flags: {@code GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT} (NO {@code GL_MAP_COHERENT_BIT})</li>
 *   <li>Map flags: {@code GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT | GL_MAP_FLUSH_EXPLICIT_BIT}</li>
 *   <li>Write-only off-heap pointer access (no CPU reads from Write-Combining memory)</li>
 *   <li>At most ONE {@code glFlushMappedNamedBufferRange} call per frame for the contiguous written slice</li>
 * </ul>
 */
public final class ExplicitFlushRingBuffer implements AutoCloseable {
    public static final int DEFAULT_FRAMES_IN_FLIGHT = 3;
    public static final int STORAGE_FLAGS = GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT;
    public static final int MAP_FLAGS =
        GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT | GL30C.GL_MAP_FLUSH_EXPLICIT_BIT;

    private static final long FENCE_POLL_STEP_NS = 1_000_000L;
    private static final long MAX_FENCE_WAIT_NS = 5_000_000_000L;

    /**
     * Reusable mutable allocation result so callers perform zero heap allocations per frame.
     */
    public static final class Allocation {
        public long writePtr;
        public long bufferOffset;
        public int byteLength;
    }

    /**
     * Pure CPU ring-slice math (testable without an OpenGL context).
     */
    public static final class RingSliceMath {
        private final long slotCapacityBytes;
        private final int framesInFlight;
        private final long totalCapacityBytes;

        private int currentSlot;
        private boolean frameActive;
        private long cursorInSlot;
        private boolean flushedThisFrame;
        private long lastAllocatedBufferOffset;
        private long lastFlushOffset;
        private long lastFlushLength;
        private int flushCountThisFrame;
        private long totalFlushCount;

        public RingSliceMath(long slotCapacityBytes, int framesInFlight) {
            if (slotCapacityBytes <= 0L) {
                throw new IllegalArgumentException("slotCapacityBytes must be > 0, got " + slotCapacityBytes);
            }
            if (framesInFlight <= 0) {
                throw new IllegalArgumentException("framesInFlight must be > 0, got " + framesInFlight);
            }
            this.slotCapacityBytes = slotCapacityBytes;
            this.framesInFlight = framesInFlight;
            this.totalCapacityBytes = Math.multiplyExact(slotCapacityBytes, (long) framesInFlight);
        }

        public int beginFrame() {
            if (frameActive) {
                throw new IllegalStateException("beginFrame called while previous frame was not ended");
            }
            frameActive = true;
            cursorInSlot = 0L;
            flushedThisFrame = false;
            lastAllocatedBufferOffset = currentSlot * slotCapacityBytes;
            lastFlushOffset = currentSlot * slotCapacityBytes;
            lastFlushLength = 0L;
            flushCountThisFrame = 0;
            return currentSlot;
        }

        public long allocateBufferOffset(int bytes, int align) {
            if (!frameActive) {
                throw new IllegalStateException("allocate called outside beginFrame/endFrame");
            }
            if (flushedThisFrame) {
                throw new IllegalStateException("Cannot allocate in current frame after flushFrame()");
            }
            if (bytes < 0) {
                throw new IllegalArgumentException("bytes must be >= 0, got " + bytes);
            }
            if (align <= 0 || (align & (align - 1)) != 0) {
                throw new IllegalArgumentException("align must be a power of 2, got " + align);
            }
            long alignedRel = alignUp(cursorInSlot, align);
            long nextRel = alignedRel + bytes;
            if (nextRel > slotCapacityBytes) {
                throw new IllegalStateException(
                    "Ring slice overflow in slot " + currentSlot + ": requested " + bytes
                        + "B (aligned offset " + alignedRel + ") exceeds slot capacity " + slotCapacityBytes + "B"
                );
            }
            cursorInSlot = nextRel;
            long bufferOffset = (long) currentSlot * slotCapacityBytes + alignedRel;
            lastAllocatedBufferOffset = bufferOffset;
            return bufferOffset;
        }

        /**
         * Prepares the single contiguous flush span for the current frame.
         *
         * @return {@code true} if a non-empty flush should be issued, {@code false} if nothing was written or already flushed.
         */
        public boolean prepareSingleFlush() {
            if (!frameActive) {
                throw new IllegalStateException("flushFrame called outside beginFrame/endFrame");
            }
            if (flushedThisFrame || cursorInSlot == 0L) {
                return false;
            }
            flushedThisFrame = true;
            lastFlushOffset = (long) currentSlot * slotCapacityBytes;
            lastFlushLength = cursorInSlot;
            flushCountThisFrame++;
            totalFlushCount++;
            return true;
        }

        public int endFrame() {
            if (!frameActive) {
                throw new IllegalStateException("endFrame called without active frame");
            }
            int finishedSlot = currentSlot;
            frameActive = false;
            currentSlot = (currentSlot + 1) % framesInFlight;
            return finishedSlot;
        }

        public static long alignUp(long value, int align) {
            long mask = align - 1L;
            return (value + mask) & ~mask;
        }

        public long slotCapacityBytes() {
            return slotCapacityBytes;
        }

        public int framesInFlight() {
            return framesInFlight;
        }

        public long totalCapacityBytes() {
            return totalCapacityBytes;
        }

        public int currentSlot() {
            return currentSlot;
        }

        public boolean isFrameActive() {
            return frameActive;
        }

        public long writtenBytesInCurrentFrame() {
            return cursorInSlot;
        }

        public long remainingBytesInCurrentFrame(int align) {
            if (align <= 0 || (align & (align - 1)) != 0) {
                throw new IllegalArgumentException("align must be a power of 2, got " + align);
            }
            if (!frameActive) {
                return slotCapacityBytes;
            }
            if (flushedThisFrame) {
                return 0L;
            }
            long alignedRel = alignUp(cursorInSlot, align);
            return Math.max(0L, slotCapacityBytes - alignedRel);
        }

        public boolean isFlushedThisFrame() {
            return flushedThisFrame;
        }

        public long lastAllocatedBufferOffset() {
            return lastAllocatedBufferOffset;
        }

        public long lastFlushOffset() {
            return lastFlushOffset;
        }

        public long lastFlushLength() {
            return lastFlushLength;
        }

        public int flushCountThisFrame() {
            return flushCountThisFrame;
        }

        public long totalFlushCount() {
            return totalFlushCount;
        }
    }

    private final GlBuffer buffer;
    private final RingSliceMath sliceMath;
    private final long mappedBasePtr;
    private final long[] fences;
    private long accumulatedFenceWaitNs;
    private boolean closed;

    public ExplicitFlushRingBuffer(long slotCapacityBytes) {
        this(slotCapacityBytes, DEFAULT_FRAMES_IN_FLIGHT);
    }

    public ExplicitFlushRingBuffer(long slotCapacityBytes, int framesInFlight) {
        validateStorageFlags(STORAGE_FLAGS);
        validateMapFlags(MAP_FLAGS);

        this.sliceMath = new RingSliceMath(slotCapacityBytes, framesInFlight);
        this.fences = new long[framesInFlight];
        this.buffer = new GlBuffer();
        boolean mappedOk = false;
        try {
            this.buffer.allocateImmutable(sliceMath.totalCapacityBytes(), STORAGE_FLAGS);
            ByteBuffer mapped = GL45C.glMapNamedBufferRange(
                buffer.id(),
                0L,
                sliceMath.totalCapacityBytes(),
                MAP_FLAGS
            );
            if (mapped == null) {
                throw new IllegalStateException("glMapNamedBufferRange returned null");
            }
            this.mappedBasePtr = MemoryUtil.memAddress(mapped);
            mappedOk = true;
        } finally {
            if (!mappedOk) {
                this.buffer.close();
            }
        }
    }

    public static void validateStorageFlags(int flags) {
        if ((flags & GL44C.GL_MAP_COHERENT_BIT) != 0) {
            throw new IllegalArgumentException("GL_MAP_COHERENT_BIT is forbidden (SPEC §2.5)");
        }
        int required = GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT;
        if ((flags & required) != required) {
            throw new IllegalArgumentException("Storage flags must include GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT");
        }
    }

    public static void validateMapFlags(int flags) {
        if ((flags & GL44C.GL_MAP_COHERENT_BIT) != 0) {
            throw new IllegalArgumentException("GL_MAP_COHERENT_BIT is forbidden (SPEC §2.5)");
        }
        int required = GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT | GL30C.GL_MAP_FLUSH_EXPLICIT_BIT;
        if ((flags & required) != required) {
            throw new IllegalArgumentException(
                "Map flags must include GL_MAP_PERSISTENT_BIT | GL_MAP_WRITE_BIT | GL_MAP_FLUSH_EXPLICIT_BIT"
            );
        }
    }

    /**
     * Begins a CPU write frame on the next ring slot, waiting via {@code glClientWaitSync} only if
     * that slot still has an unsignaled GPU fence.
     */
    public int beginFrame() {
        ensureOpen();
        int slot = sliceMath.currentSlot();
        waitAndDeleteFence(slot);
        return sliceMath.beginFrame();
    }

    /**
     * Allocates {@code bytes} aligned to {@code align} in the current frame slice, returning the
     * write-only off-heap pointer. Retrieve the matching buffer offset via {@link #lastAllocatedBufferOffset()}.
     */
    public long allocatePtr(int bytes, int align) {
        ensureOpen();
        long bufferOffset = sliceMath.allocateBufferOffset(bytes, align);
        return mappedBasePtr + bufferOffset;
    }

    /**
     * Zero-allocation variant populating a caller-owned {@link Allocation} struct.
     */
    public void allocate(int bytes, int align, Allocation out) {
        ensureOpen();
        if (out == null) {
            throw new IllegalArgumentException("out must not be null");
        }
        long bufferOffset = sliceMath.allocateBufferOffset(bytes, align);
        out.writePtr = mappedBasePtr + bufferOffset;
        out.bufferOffset = bufferOffset;
        out.byteLength = bytes;
    }

    /**
     * Issues at most ONE {@code glFlushMappedNamedBufferRange} call for the contiguous range written
     * in the current frame.
     *
     * @return {@code true} if a flush was issued, {@code false} if nothing was written or already flushed.
     */
    public boolean flushFrame() {
        ensureOpen();
        if (!sliceMath.prepareSingleFlush()) {
            return false;
        }
        long offset = sliceMath.lastFlushOffset();
        long length = sliceMath.lastFlushLength();
        long totalCap = sliceMath.totalCapacityBytes();
        if (offset < 0L || length <= 0L || length > totalCap - offset) {
            throw new IndexOutOfBoundsException(
                "ExplicitFlushRingBuffer flush range [" + offset + ", " + (offset + length)
                    + ") exceeds capacity " + totalCap
            );
        }
        GL45C.glFlushMappedNamedBufferRange(
            buffer.id(),
            offset,
            length
        );
        return true;
    }

    /**
     * Ends the current frame, automatically flushing if needed and inserting a {@code glFenceSync}
     * for the finished slot.
     */
    public void endFrame() {
        ensureOpen();
        flushFrame();
        int finishedSlot = sliceMath.endFrame();
        if (fences[finishedSlot] != 0L) {
            GL32C.glDeleteSync(fences[finishedSlot]);
        }
        fences[finishedSlot] = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    public int bufferId() {
        return buffer.id();
    }

    public GlBuffer buffer() {
        return buffer;
    }

    public long mappedBasePtr() {
        return mappedBasePtr;
    }

    public long slotCapacityBytes() {
        return sliceMath.slotCapacityBytes();
    }

    public int framesInFlight() {
        return sliceMath.framesInFlight();
    }

    public long totalCapacityBytes() {
        return sliceMath.totalCapacityBytes();
    }

    public long lastAllocatedBufferOffset() {
        return sliceMath.lastAllocatedBufferOffset();
    }

    public long writtenBytesInCurrentFrame() {
        return sliceMath.writtenBytesInCurrentFrame();
    }

    public long remainingBytesInCurrentFrame(int align) {
        return sliceMath.remainingBytesInCurrentFrame(align);
    }

    public boolean isFrameActive() {
        return sliceMath.isFrameActive();
    }

    public int flushCountInCurrentFrame() {
        return sliceMath.flushCountThisFrame();
    }

    public long totalFlushCount() {
        return sliceMath.totalFlushCount();
    }

    public long lastFlushOffset() {
        return sliceMath.lastFlushOffset();
    }

    public long lastFlushLength() {
        return sliceMath.lastFlushLength();
    }

    /**
     * Returns and resets accumulated nanosecond duration spent waiting in {@code waitAndDeleteFence}
     * with zero heap allocation.
     */
    public long consumeFenceWaitNs() {
        long ns = accumulatedFenceWaitNs;
        accumulatedFenceWaitNs = 0L;
        return ns;
    }

    /**
     * Polls all non-zero GPU fences strictly non-blockingly ({@code timeout = 0L}), deleting any
     * signaled fences.
     *
     * @return {@code true} iff every slot fence is {@code 0L} (signaled or never set).
     */
    public boolean areAllFencesSignaled() {
        if (closed) {
            return true;
        }
        boolean allSignaled = true;
        for (int i = 0; i < fences.length; i++) {
            long fence = fences[i];
            if (fence == 0L) {
                continue;
            }
            int status = GL32C.glClientWaitSync(fence, 0, 0L);
            if (status == GL32C.GL_ALREADY_SIGNALED
                || status == GL32C.GL_CONDITION_SATISFIED
                || status == GL32C.GL_WAIT_FAILED) {
                GL32C.glDeleteSync(fence);
                fences[i] = 0L;
            } else {
                allSignaled = false;
            }
        }
        return allSignaled;
    }

    /**
     * Waits for and deletes every non-zero GPU fence across all ring slots {@code 0 .. framesInFlight - 1}.
     */
    public void waitForAllFences() {
        for (int i = 0; i < fences.length; i++) {
            waitAndDeleteFence(i);
        }
    }

    private void waitAndDeleteFence(int slot) {
        long fence = fences[slot];
        if (fence == 0L) {
            return;
        }
        long t0 = System.nanoTime();
        try {
            long elapsed = 0L;
            int flags = GL32C.GL_SYNC_FLUSH_COMMANDS_BIT;
            long timeout = 0L;
            while (true) {
                int status = GL32C.glClientWaitSync(fence, flags, timeout);
                if (status == GL32C.GL_ALREADY_SIGNALED || status == GL32C.GL_CONDITION_SATISFIED) {
                    break;
                }
                if (status == GL32C.GL_WAIT_FAILED) {
                    GL32C.glDeleteSync(fence);
                    fences[slot] = 0L;
                    throw new IllegalStateException("glClientWaitSync failed for ring slot " + slot);
                }
                if (elapsed >= MAX_FENCE_WAIT_NS) {
                    GL32C.glDeleteSync(fence);
                    fences[slot] = 0L;
                    throw new IllegalStateException("Timed out waiting for ring slot " + slot + " GPU fence");
                }
                flags = 0;
                timeout = FENCE_POLL_STEP_NS;
                elapsed += FENCE_POLL_STEP_NS;
            }
            GL32C.glDeleteSync(fence);
            fences[slot] = 0L;
        } finally {
            accumulatedFenceWaitNs += System.nanoTime() - t0;
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("ExplicitFlushRingBuffer is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try {
                waitForAllFences();
            } finally {
                for (int i = 0; i < fences.length; i++) {
                    if (fences[i] != 0L) {
                        GL32C.glDeleteSync(fences[i]);
                        fences[i] = 0L;
                    }
                }
                Arrays.fill(fences, 0L);
                if (!buffer.isClosed()) {
                    GL45C.glUnmapNamedBuffer(buffer.id());
                    buffer.close();
                }
            }
        }
    }
}
