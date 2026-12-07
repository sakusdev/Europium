package org.sakus.europium.pipeline.voxel;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.layout.VoxelSectionMaskLayout;
import org.lwjgl.system.MemoryUtil;

/**
 * Pure-Java off-heap mirror and GPU DMA manager for 2-level voxel occupancy masks
 * ({@code SolidMask} and {@code ApproxMask}, 520 bytes per section, SPEC §6 Pass 5a & C6).
 *
 * <p>Strictly enforces {@code SolidMask ⊆ ApproxMask} on every write.
 */
public final class VoxelMaskManager implements AutoCloseable {
    private static final int MAX_DIRTY_SPANS = 4096;

    private int maxSections;
    private long solidMirrorPtr;
    private long approxMirrorPtr;
    private final int[] dirtyStarts = new int[MAX_DIRTY_SPANS];
    private final int[] dirtyEnds = new int[MAX_DIRTY_SPANS];
    private int dirtySpanCount;
    private boolean allDirty;
    private boolean closed;

    public VoxelMaskManager(int maxSections) {
        if (maxSections <= 0) {
            throw new IllegalArgumentException("maxSections must be > 0");
        }
        this.maxSections = maxSections;
        long bytes = totalBufferBytes();
        this.solidMirrorPtr = MemoryUtil.nmemCalloc(1L, bytes);
        this.approxMirrorPtr = MemoryUtil.nmemCalloc(1L, bytes);
    }

    public int maxSections() {
        return maxSections;
    }

    public long totalBufferBytes() {
        return (long) (maxSections + 1) * VoxelSectionMaskLayout.SIZE_BYTES;
    }

    public void ensureCapacity(int requiredMaxSections) {
        ensureOpen();
        if (requiredMaxSections <= maxSections) {
            return;
        }
        long oldBytes = totalBufferBytes();
        int nextMax = Math.max(requiredMaxSections, maxSections * 2);
        long newBytes = (long) (nextMax + 1) * VoxelSectionMaskLayout.SIZE_BYTES;
        long nextSolid = MemoryUtil.nmemRealloc(solidMirrorPtr, newBytes);
        long nextApprox = MemoryUtil.nmemRealloc(approxMirrorPtr, newBytes);
        if (nextSolid == 0L || nextApprox == 0L) {
            throw new OutOfMemoryError("Failed reallocating VoxelMaskManager mirror buffers to " + newBytes);
        }
        if (newBytes > oldBytes) {
            MemoryUtil.memSet(nextSolid + oldBytes, 0, newBytes - oldBytes);
            MemoryUtil.memSet(nextApprox + oldBytes, 0, newBytes - oldBytes);
        }
        this.solidMirrorPtr = nextSolid;
        this.approxMirrorPtr = nextApprox;
        this.maxSections = nextMax;
    }

    /**
     * Copies 520-byte {@code SolidMask} and {@code ApproxMask} payloads for {@code sectionId},
     * clamping {@code ApproxMask = SolidMask | ApproxMask} to guarantee {@code SolidMask ⊆ ApproxMask}.
     */
    public void setSectionMasks(int sectionId, long solidSrcPtr, long approxSrcPtr) {
        ensureOpen();
        if (sectionId <= 0 || sectionId > maxSections) {
            throw new IndexOutOfBoundsException("sectionId=" + sectionId + " out of [1.." + maxSections + "]");
        }
        long offset = (long) sectionId * VoxelSectionMaskLayout.SIZE_BYTES;
        long solidDst = solidMirrorPtr + offset;
        long approxDst = approxMirrorPtr + offset;

        if (solidSrcPtr != 0L) {
            MemoryUtil.memCopy(solidSrcPtr, solidDst, VoxelSectionMaskLayout.SIZE_BYTES);
        } else {
            VoxelSectionMaskLayout.clear(solidDst);
        }
        if (approxSrcPtr != 0L) {
            MemoryUtil.memCopy(approxSrcPtr, approxDst, VoxelSectionMaskLayout.SIZE_BYTES);
        } else {
            VoxelSectionMaskLayout.clear(approxDst);
        }

        // Enforce C6 invariant SolidMask ⊆ ApproxMask (summary + all 64 bricks via 64-bit OR)
        long solidSum = VoxelSectionMaskLayout.readSummaryMask(solidDst);
        long approxSum = VoxelSectionMaskLayout.readSummaryMask(approxDst);
        VoxelSectionMaskLayout.writeSummaryMask(approxDst, solidSum | approxSum);
        for (int b = 0; b < VoxelSectionMaskLayout.BRICK_COUNT; b++) {
            long sb = VoxelSectionMaskLayout.readBrickMask(solidDst, b);
            long ab = VoxelSectionMaskLayout.readBrickMask(approxDst, b);
            if ((sb & ~ab) != 0L) {
                VoxelSectionMaskLayout.writeBrickMask(approxDst, b, sb | ab);
            }
        }
        markDirty(sectionId, sectionId + 1);
    }

    public void setVoxel(int sectionId, int lx, int ly, int lz, boolean solidOpaque, boolean approxOccluder) {
        ensureOpen();
        if (sectionId <= 0 || sectionId > maxSections) {
            throw new IndexOutOfBoundsException("sectionId=" + sectionId);
        }
        long offset = (long) sectionId * VoxelSectionMaskLayout.SIZE_BYTES;
        VoxelSectionMaskLayout.setVoxel(solidMirrorPtr + offset, lx, ly, lz, solidOpaque);
        VoxelSectionMaskLayout.setVoxel(approxMirrorPtr + offset, lx, ly, lz, solidOpaque || approxOccluder);
        markDirty(sectionId, sectionId + 1);
    }

    public void clearSection(int sectionId) {
        ensureOpen();
        if (sectionId <= 0 || sectionId > maxSections) {
            return;
        }
        long offset = (long) sectionId * VoxelSectionMaskLayout.SIZE_BYTES;
        VoxelSectionMaskLayout.clear(solidMirrorPtr + offset);
        VoxelSectionMaskLayout.clear(approxMirrorPtr + offset);
        markDirty(sectionId, sectionId + 1);
    }

    public boolean verifySubsetInvariant(int sectionId) {
        ensureOpen();
        if (sectionId <= 0 || sectionId > maxSections) {
            return false;
        }
        long offset = (long) sectionId * VoxelSectionMaskLayout.SIZE_BYTES;
        long solidDst = solidMirrorPtr + offset;
        long approxDst = approxMirrorPtr + offset;
        long sSum = VoxelSectionMaskLayout.readSummaryMask(solidDst);
        long aSum = VoxelSectionMaskLayout.readSummaryMask(approxDst);
        if ((sSum & ~aSum) != 0L) {
            return false;
        }
        for (int b = 0; b < VoxelSectionMaskLayout.BRICK_COUNT; b++) {
            long sb = VoxelSectionMaskLayout.readBrickMask(solidDst, b);
            long ab = VoxelSectionMaskLayout.readBrickMask(approxDst, b);
            if ((sb & ~ab) != 0L) {
                return false;
            }
        }
        return true;
    }

    public long solidSectionPtr(int sectionId) {
        return solidMirrorPtr + (long) sectionId * VoxelSectionMaskLayout.SIZE_BYTES;
    }

    public long approxSectionPtr(int sectionId) {
        return approxMirrorPtr + (long) sectionId * VoxelSectionMaskLayout.SIZE_BYTES;
    }

    public boolean hasDirtySpans() {
        return allDirty || dirtySpanCount > 0;
    }

    public void markAllDirty() {
        allDirty = true;
        dirtySpanCount = 0;
    }

    public long queueDirtyUploads(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer solidGpuBuf,
        GlBuffer approxGpuBuf,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        ensureOpen();
        if (!allDirty && dirtySpanCount == 0) {
            return 0L;
        }
        long bytesCopied = 0L;
        if (allDirty) {
            long bytes = totalBufferBytes();
            int chunkBytes = Math.toIntExact(bytes);
            stagingRing.allocate(chunkBytes, VoxelSectionMaskLayout.ALIGNMENT, allocScratch);
            MemoryUtil.memCopy(solidMirrorPtr, allocScratch.writePtr, bytes);
            dmaTransfer.queueCopy(allocScratch.bufferOffset, solidGpuBuf, 0L, bytes);
            stagingRing.allocate(chunkBytes, VoxelSectionMaskLayout.ALIGNMENT, allocScratch);
            MemoryUtil.memCopy(approxMirrorPtr, allocScratch.writePtr, bytes);
            dmaTransfer.queueCopy(allocScratch.bufferOffset, approxGpuBuf, 0L, bytes);
            bytesCopied = bytes * 2L;
            allDirty = false;
            dirtySpanCount = 0;
            return bytesCopied;
        }

        for (int i = 0; i < dirtySpanCount; i++) {
            int s = dirtyStarts[i];
            int e = dirtyEnds[i];
            if (e <= s) {
                continue;
            }
            long byteOff = (long) s * VoxelSectionMaskLayout.SIZE_BYTES;
            long byteLen = (long) (e - s) * VoxelSectionMaskLayout.SIZE_BYTES;
            int chunkLen = Math.toIntExact(byteLen);

            stagingRing.allocate(chunkLen, VoxelSectionMaskLayout.ALIGNMENT, allocScratch);
            MemoryUtil.memCopy(solidMirrorPtr + byteOff, allocScratch.writePtr, byteLen);
            dmaTransfer.queueCopy(allocScratch.bufferOffset, solidGpuBuf, byteOff, byteLen);

            stagingRing.allocate(chunkLen, VoxelSectionMaskLayout.ALIGNMENT, allocScratch);
            MemoryUtil.memCopy(approxMirrorPtr + byteOff, allocScratch.writePtr, byteLen);
            dmaTransfer.queueCopy(allocScratch.bufferOffset, approxGpuBuf, byteOff, byteLen);

            bytesCopied += byteLen * 2L;
        }
        dirtySpanCount = 0;
        return bytesCopied;
    }

    private void markDirty(int start, int end) {
        if (allDirty || end <= start) {
            return;
        }
        for (int i = 0; i < dirtySpanCount; i++) {
            if (start <= dirtyEnds[i] && end >= dirtyStarts[i]) {
                dirtyStarts[i] = Math.min(dirtyStarts[i], start);
                dirtyEnds[i] = Math.max(dirtyEnds[i], end);
                return;
            }
        }
        if (dirtySpanCount < MAX_DIRTY_SPANS) {
            dirtyStarts[dirtySpanCount] = start;
            dirtyEnds[dirtySpanCount] = end;
            dirtySpanCount++;
        } else {
            allDirty = true;
            dirtySpanCount = 0;
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("VoxelMaskManager is closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            MemoryUtil.nmemFree(solidMirrorPtr);
            MemoryUtil.nmemFree(approxMirrorPtr);
            solidMirrorPtr = 0L;
            approxMirrorPtr = 0L;
        }
    }
}
