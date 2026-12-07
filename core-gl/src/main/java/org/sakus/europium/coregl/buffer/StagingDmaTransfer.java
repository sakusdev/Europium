package org.sakus.europium.coregl.buffer;

import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.opengl.GL45C;

import java.util.Arrays;
import java.util.Objects;

/**
 * Pass 1 Frame Prologue DMA transfer queue.
 *
 * <p>Accumulates staging-to-device copy descriptors in pre-allocated primitive arrays (zero per-frame heap allocation),
 * flushes the staging {@link ExplicitFlushRingBuffer} ONCE, and issues {@code glCopyNamedBufferSubData} for all queued copies.
 */
public final class StagingDmaTransfer {
    public static final int DEFAULT_INITIAL_CAPACITY = 256;

    private final ExplicitFlushRingBuffer stagingRing;

    private long[] srcOffsets;
    private int[] dstBufferIds;
    private long[] dstOffsets;
    private long[] byteLengths;
    private int queuedCount;

    public StagingDmaTransfer(ExplicitFlushRingBuffer stagingRing) {
        this(stagingRing, DEFAULT_INITIAL_CAPACITY);
    }

    public StagingDmaTransfer(ExplicitFlushRingBuffer stagingRing, int initialCapacity) {
        this.stagingRing = Objects.requireNonNull(stagingRing, "stagingRing");
        if (initialCapacity <= 0) {
            throw new IllegalArgumentException("initialCapacity must be > 0, got " + initialCapacity);
        }
        this.srcOffsets = new long[initialCapacity];
        this.dstBufferIds = new int[initialCapacity];
        this.dstOffsets = new long[initialCapacity];
        this.byteLengths = new long[initialCapacity];
    }

    public void queueCopy(long srcOffset, GlBuffer dstBuffer, long dstOffset, long byteLength) {
        if (dstBuffer == null) {
            throw new IllegalArgumentException("dstBuffer must not be null");
        }
        if (dstOffset < 0 || byteLength < 0) {
            throw new IllegalArgumentException(
                "Negative DMA copy parameter: srcOffset=" + srcOffset
                    + ", dstOffset=" + dstOffset + ", byteLength=" + byteLength
            );
        }
        long dstCap = dstBuffer.sizeBytes();
        if (dstOffset > dstCap || byteLength > dstCap - dstOffset) {
            throw new IndexOutOfBoundsException(
                "DMA dst range [" + dstOffset + ", " + (dstOffset + byteLength)
                    + ") exceeds dstBuffer capacity " + dstCap
            );
        }
        queueCopy(srcOffset, dstBuffer.id(), dstOffset, byteLength);
    }

    public void queueCopy(long srcOffset, int dstBufferId, long dstOffset, long byteLength) {
        if (srcOffset < 0 || dstOffset < 0 || byteLength < 0) {
            throw new IllegalArgumentException(
                "Negative DMA copy parameter: srcOffset=" + srcOffset
                    + ", dstOffset=" + dstOffset + ", byteLength=" + byteLength
            );
        }
        long srcCap = stagingRing.totalCapacityBytes();
        if (srcOffset > srcCap || byteLength > srcCap - srcOffset) {
            throw new IndexOutOfBoundsException(
                "DMA src range [" + srcOffset + ", " + (srcOffset + byteLength)
                    + ") exceeds stagingRing capacity " + srcCap
            );
        }
        if (dstBufferId <= 0) {
            throw new IllegalArgumentException("dstBufferId must be > 0, got " + dstBufferId);
        }
        if (byteLength == 0L) {
            return;
        }
        ensureCapacity(queuedCount + 1);
        int idx = queuedCount++;
        srcOffsets[idx] = srcOffset;
        dstBufferIds[idx] = dstBufferId;
        dstOffsets[idx] = dstOffset;
        byteLengths[idx] = byteLength;
    }

    /**
     * Flushes the staging ring buffer once and executes all queued {@code glCopyNamedBufferSubData} transfers.
     *
     * @return number of DMA copy commands executed.
     */
    public int executePrologueCopies() {
        stagingRing.flushFrame();
        int count = queuedCount;
        int srcBufferId = stagingRing.bufferId();
        for (int i = 0; i < count; i++) {
            GL45C.glCopyNamedBufferSubData(
                srcBufferId,
                dstBufferIds[i],
                srcOffsets[i],
                dstOffsets[i],
                byteLengths[i]
            );
        }
        queuedCount = 0;
        return count;
    }

    public int queuedCount() {
        return queuedCount;
    }

    public void clearQueue() {
        queuedCount = 0;
    }

    private void ensureCapacity(int required) {
        if (required <= srcOffsets.length) {
            return;
        }
        int newCap = Math.max(required, srcOffsets.length << 1);
        srcOffsets = Arrays.copyOf(srcOffsets, newCap);
        dstBufferIds = Arrays.copyOf(dstBufferIds, newCap);
        dstOffsets = Arrays.copyOf(dstOffsets, newCap);
        byteLengths = Arrays.copyOf(byteLengths, newCap);
    }
}
