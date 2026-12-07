package org.sakus.europium.pipeline.translucent;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.layout.TranslucentQuadLayout;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;

/**
 * Pure-Java Layer 1c Translucent geometry manager (Water SSR, OIT Translucent, Additive/Special).
 *
 * <p>Manages off-heap 32-byte {@link TranslucentQuadLayout} records partitioned by bucket and linked
 * per section ID for O(sectionQuads) unload/rebuild without scanning all quads.
 */
public final class TranslucentPassManager implements AutoCloseable {
    public static final int BUCKET_WATER_SSR = 0;
    public static final int BUCKET_OIT_TRANSLUCENT = 1;
    public static final int BUCKET_ADDITIVE_SPECIAL = 2;
    public static final int BUCKET_COUNT = 3;

    private long mirrorPtr;
    private int capacityQuads;
    private int countQuads;

    private final int[] bucketCounts = new int[BUCKET_COUNT];
    private final int[] sectionFirstQuad;
    private int[] quadNextInSection;
    private int[] quadSectionId;
    private byte[] quadBucket;
    private boolean[] quadActive;

    private long bucketScratchPtr;
    private int bucketScratchCap;
    private boolean dirty = true;
    private boolean closed;

    public TranslucentPassManager(int maxSections, int initialCapacityQuads) {
        this.capacityQuads = Math.max(256, initialCapacityQuads);
        this.mirrorPtr = MemoryUtil.nmemCalloc(this.capacityQuads, TranslucentQuadLayout.SIZE_BYTES);
        this.sectionFirstQuad = new int[Math.max(16, maxSections)];
        Arrays.fill(this.sectionFirstQuad, -1);
        this.quadNextInSection = new int[this.capacityQuads];
        Arrays.fill(this.quadNextInSection, -1);
        this.quadSectionId = new int[this.capacityQuads];
        this.quadBucket = new byte[this.capacityQuads];
        this.quadActive = new boolean[this.capacityQuads];
        this.bucketScratchCap = this.capacityQuads;
        this.bucketScratchPtr = MemoryUtil.nmemCalloc(this.bucketScratchCap, TranslucentQuadLayout.SIZE_BYTES);
    }

    public int countQuads() {
        return countQuads;
    }

    public int bucketCount(int bucket) {
        return (bucket >= 0 && bucket < BUCKET_COUNT) ? bucketCounts[bucket] : 0;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void removeSection(int sectionId) {
        ensureOpen();
        if (sectionId <= 0 || sectionId >= sectionFirstQuad.length) {
            return;
        }
        int q = sectionFirstQuad[sectionId];
        if (q < 0) {
            return;
        }
        while (q >= 0) {
            int next = quadNextInSection[q];
            if (quadActive[q]) {
                quadActive[q] = false;
                int b = quadBucket[q] & 0xFF;
                if (b < BUCKET_COUNT && bucketCounts[b] > 0) {
                    bucketCounts[b]--;
                }
                countQuads = Math.max(0, countQuads - 1);
            }
            quadNextInSection[q] = -1;
            quadSectionId[q] = 0;
            q = next;
        }
        sectionFirstQuad[sectionId] = -1;
        dirty = true;
    }

    public void addSectionQuads(int sectionId, int bucket, long srcQuadsPtr, int quadCount) {
        ensureOpen();
        if (sectionId <= 0 || sectionId >= sectionFirstQuad.length || srcQuadsPtr == 0L || quadCount <= 0) {
            return;
        }
        int clampedBucket = Math.max(0, Math.min(BUCKET_COUNT - 1, bucket));
        ensureCapacity(maxSlotIndex() + quadCount + 16);

        int head = sectionFirstQuad[sectionId];
        for (int i = 0; i < quadCount; i++) {
            int slot = allocateFreeOrAppendSlot();
            long src = srcQuadsPtr + (long) i * TranslucentQuadLayout.SIZE_BYTES;
            long dst = mirrorPtr + (long) slot * TranslucentQuadLayout.SIZE_BYTES;
            MemoryUtil.memCopy(src, dst, TranslucentQuadLayout.SIZE_BYTES);
            quadActive[slot] = true;
            quadSectionId[slot] = sectionId;
            quadBucket[slot] = (byte) clampedBucket;
            quadNextInSection[slot] = head;
            head = slot;
            bucketCounts[clampedBucket]++;
            countQuads++;
        }
        sectionFirstQuad[sectionId] = head;
        dirty = true;
    }

    public void clearAll() {
        ensureOpen();
        Arrays.fill(sectionFirstQuad, -1);
        Arrays.fill(quadNextInSection, -1);
        Arrays.fill(quadActive, false);
        Arrays.fill(bucketCounts, 0);
        countQuads = 0;
        highestAllocatedSlot = 0;
        dirty = true;
    }

    private int highestAllocatedSlot;

    private int maxSlotIndex() {
        return highestAllocatedSlot;
    }

    private int allocateFreeOrAppendSlot() {
        if (highestAllocatedSlot < capacityQuads) {
            return highestAllocatedSlot++;
        }
        for (int i = 0; i < capacityQuads; i++) {
            if (!quadActive[i]) {
                return i;
            }
        }
        ensureCapacity(capacityQuads * 2);
        return highestAllocatedSlot++;
    }

    private void ensureCapacity(int required) {
        if (required <= capacityQuads) {
            return;
        }
        int newCap = Math.max(required, capacityQuads * 2);
        mirrorPtr = MemoryUtil.nmemRealloc(mirrorPtr, (long) newCap * TranslucentQuadLayout.SIZE_BYTES);
        quadNextInSection = Arrays.copyOf(quadNextInSection, newCap);
        Arrays.fill(quadNextInSection, capacityQuads, newCap, -1);
        quadSectionId = Arrays.copyOf(quadSectionId, newCap);
        quadBucket = Arrays.copyOf(quadBucket, newCap);
        quadActive = Arrays.copyOf(quadActive, newCap);
        capacityQuads = newCap;

        if (newCap > bucketScratchCap) {
            bucketScratchPtr = MemoryUtil.nmemRealloc(
                bucketScratchPtr, (long) newCap * TranslucentQuadLayout.SIZE_BYTES
            );
            bucketScratchCap = newCap;
        }
    }

    /**
     * Packs active quads ordered by bucket ({@code WATER_SSR}, {@code OIT_TRANSLUCENT}, {@code ADDITIVE_SPECIAL}),
     * fills {@code outBucketOffsets[0..2]} and {@code outBucketCounts[0..2]}, and queues DMA upload when dirty.
     */
    public long syncPackedBucketsToGpu(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer gpuBuffer,
        ExplicitFlushRingBuffer.Allocation allocScratch,
        int[] outBucketOffsets,
        int[] outBucketCounts
    ) {
        ensureOpen();
        int running = 0;
        for (int b = 0; b < BUCKET_COUNT; b++) {
            outBucketOffsets[b] = running;
            outBucketCounts[b] = bucketCounts[b];
            running += bucketCounts[b];
        }
        if (!dirty || countQuads <= 0) {
            dirty = false;
            return 0L;
        }

        int writeCursor = 0;
        for (int b = 0; b < BUCKET_COUNT; b++) {
            if (bucketCounts[b] <= 0) {
                continue;
            }
            for (int i = 0; i < highestAllocatedSlot; i++) {
                if (quadActive[i] && (quadBucket[i] & 0xFF) == b) {
                    long src = mirrorPtr + (long) i * TranslucentQuadLayout.SIZE_BYTES;
                    long dst = bucketScratchPtr + (long) writeCursor * TranslucentQuadLayout.SIZE_BYTES;
                    MemoryUtil.memCopy(src, dst, TranslucentQuadLayout.SIZE_BYTES);
                    writeCursor++;
                }
            }
        }

        long bytes = (long) writeCursor * TranslucentQuadLayout.SIZE_BYTES;
        if (bytes <= 0L) {
            dirty = false;
            return 0L;
        }
        stagingRing.allocate((int) bytes, TranslucentQuadLayout.ALIGNMENT, allocScratch);
        MemoryUtil.memCopy(bucketScratchPtr, allocScratch.writePtr, bytes);
        dmaTransfer.queueCopy(allocScratch.bufferOffset, gpuBuffer, 0L, bytes);
        dirty = false;
        return bytes;
    }

    public long requiredBufferBytes() {
        return Math.max(4096L, (long) countQuads * TranslucentQuadLayout.SIZE_BYTES);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("TranslucentPassManager is closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            if (mirrorPtr != 0L) {
                MemoryUtil.nmemFree(mirrorPtr);
                mirrorPtr = 0L;
            }
            if (bucketScratchPtr != 0L) {
                MemoryUtil.nmemFree(bucketScratchPtr);
                bucketScratchPtr = 0L;
            }
        }
    }
}
