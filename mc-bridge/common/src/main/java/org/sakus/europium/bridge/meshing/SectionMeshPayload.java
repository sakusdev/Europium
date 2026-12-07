package org.sakus.europium.bridge.meshing;

import org.sakus.europium.coregl.layout.ClusterMetaLayout;
import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.coregl.layout.SubVoxelQuadLayout;
import org.sakus.europium.coregl.layout.TranslucentQuadLayout;
import org.lwjgl.system.MemoryUtil;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Off-heap CPU-side extracted geometry payload for a single 16x16x16 chunk section.
 *
 * <p>Allocated exclusively in standard host off-heap memory (never Write-Combining GPU memory and
 * with zero OpenGL calls on worker threads) and deterministically freed via {@link #close()}.
 */
public final class SectionMeshPayload implements AutoCloseable {
    /**
     * Token describing a quad bucket already copied by a worker thread into {@code WorkerStagingPool}.
     */
    public static final class StagedSlice {
        private final int slot;
        private final long bufferOffset;
        private final int byteLength;
        private final long epoch;
        private final long slotCycle;
        private final int sectionId;

        public StagedSlice(int slot, long bufferOffset, int byteLength, long epoch, long slotCycle, int sectionId) {
            this.slot = slot;
            this.bufferOffset = bufferOffset;
            this.byteLength = byteLength;
            this.epoch = epoch;
            this.slotCycle = slotCycle;
            this.sectionId = sectionId;
        }

        public int slot() {
            return slot;
        }

        public long bufferOffset() {
            return bufferOffset;
        }

        public int byteLength() {
            return byteLength;
        }

        public long epoch() {
            return epoch;
        }

        public long slotCycle() {
            return slotCycle;
        }

        public int sectionId() {
            return sectionId;
        }

        public boolean isValid() {
            return slot >= 0 && byteLength > 0 && epoch > 0L && sectionId > 0;
        }
    }

    public static final int AXIS_BUCKETS_PER_CATEGORY = 7; // 0..5 directional + 6 combined non-directional tiny bucket
    public static final int AXIS_BUCKET_TINY_OFFSET = 6;
    public static final int AXIS_BUCKET_OPAQUE_BASE = 0;
    public static final int AXIS_BUCKET_CUTOUT_BASE = 7;
    public static final int AXIS_BUCKET_LEAF_CUTOUT_BASE = 14;
    public static final int TOTAL_AXIS_DIR_BUCKETS = 21;
    public static final int LIGHT_POOL_MAX_BUFFERS = 512;

    private static final ConcurrentLinkedQueue<byte[]> LIGHT_BUFFER_POOL = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger LIGHT_POOL_SIZE = new AtomicInteger(0);
    public static final int MASK_PAIR_BYTES = 1040; // 520B SolidMask + 520B ApproxMask
    private static final ConcurrentLinkedQueue<Long> MASK_PAIR_POOL = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger MASK_PAIR_POOL_SIZE = new AtomicInteger(0);

    public static long borrowMaskPairPtr() {
        Long ptr = MASK_PAIR_POOL.poll();
        if (ptr != null) {
            MASK_PAIR_POOL_SIZE.decrementAndGet();
            MemoryUtil.memSet(ptr, 0, MASK_PAIR_BYTES);
            return ptr;
        }
        return MemoryUtil.nmemCalloc(1L, MASK_PAIR_BYTES);
    }

    public static void returnMaskPairPtr(long ptr) {
        if (ptr == 0L) {
            return;
        }
        while (true) {
            int cur = MASK_PAIR_POOL_SIZE.get();
            if (cur >= LIGHT_POOL_MAX_BUFFERS) {
                MemoryUtil.nmemFree(ptr);
                return;
            }
            if (MASK_PAIR_POOL_SIZE.compareAndSet(cur, cur + 1)) {
                MASK_PAIR_POOL.offer(ptr);
                return;
            }
        }
    }

    public static byte[] borrowLightBuffer() {
        byte[] buf = LIGHT_BUFFER_POOL.poll();
        if (buf != null) {
            LIGHT_POOL_SIZE.decrementAndGet();
            return buf;
        }
        return new byte[SectionInfoLayout.PAGE_VOXELS];
    }

    public static void returnLightBuffer(byte[] buf) {
        if (buf == null || buf.length != SectionInfoLayout.PAGE_VOXELS) {
            return;
        }
        while (true) {
            int cur = LIGHT_POOL_SIZE.get();
            if (cur >= LIGHT_POOL_MAX_BUFFERS) {
                return;
            }
            if (LIGHT_POOL_SIZE.compareAndSet(cur, cur + 1)) {
                LIGHT_BUFFER_POOL.offer(buf);
                return;
            }
        }
    }

    static int lightBufferPoolSize() {
        return LIGHT_POOL_SIZE.get();
    }

    private final int secX;
    private final int secY;
    private final int secZ;

    private long axisOpaquePtr;
    private final int axisOpaqueCount;
    private final StagedSlice axisOpaqueStaged;

    private long axisCutoutPtr;
    private final int axisCutoutCount;
    private final StagedSlice axisCutoutStaged;

    private long subVoxelOpaquePtr;
    private final int subVoxelOpaqueCount;
    private final StagedSlice subVoxelOpaqueStaged;

    private long subVoxelCutoutPtr;
    private final int subVoxelCutoutCount;
    private final StagedSlice subVoxelCutoutStaged;

    private long clusterMetaPtr;
    private final int clusterMetaCount;
    private final int sectionLightEntry;
    private byte[] voxelLight4096;
    private long voxelMaskPairPtr;
    private long translucentWaterPtr;
    private int translucentWaterCount;
    private long translucentOitPtr;
    private int translucentOitCount;
    private long translucentAdditivePtr;
    private int translucentAdditiveCount;

    private final int rawAxisQuadCount;
    private final int greedyAxisQuadCount;
    private final int axisLeafCutoutCount;
    private final int[] axisBucketCounts;
    private final float[] axisBucketBounds;

    private boolean closed;

    public SectionMeshPayload(
        int secX,
        int secY,
        int secZ,
        long axisOpaquePtr,
        int axisOpaqueCount,
        long axisCutoutPtr,
        int axisCutoutCount,
        long subVoxelOpaquePtr,
        int subVoxelOpaqueCount,
        long subVoxelCutoutPtr,
        int subVoxelCutoutCount,
        long clusterMetaPtr,
        int clusterMetaCount
    ) {
        this(
            secX, secY, secZ,
            axisOpaquePtr, axisOpaqueCount,
            axisCutoutPtr, axisCutoutCount,
            subVoxelOpaquePtr, subVoxelOpaqueCount,
            subVoxelCutoutPtr, subVoxelCutoutCount,
            clusterMetaPtr, clusterMetaCount,
            SectionInfoLayout.encodeUniformLightEntry(15, 0)
        );
    }

    public SectionMeshPayload(
        int secX,
        int secY,
        int secZ,
        long axisOpaquePtr,
        int axisOpaqueCount,
        long axisCutoutPtr,
        int axisCutoutCount,
        long subVoxelOpaquePtr,
        int subVoxelOpaqueCount,
        long subVoxelCutoutPtr,
        int subVoxelCutoutCount,
        long clusterMetaPtr,
        int clusterMetaCount,
        int sectionLightEntry
    ) {
        this(
            secX, secY, secZ,
            axisOpaquePtr, axisOpaqueCount, null,
            axisCutoutPtr, axisCutoutCount, null,
            subVoxelOpaquePtr, subVoxelOpaqueCount, null,
            subVoxelCutoutPtr, subVoxelCutoutCount, null,
            clusterMetaPtr, clusterMetaCount,
            sectionLightEntry
        );
    }

    public SectionMeshPayload(
        int secX,
        int secY,
        int secZ,
        long axisOpaquePtr,
        int axisOpaqueCount,
        StagedSlice axisOpaqueStaged,
        long axisCutoutPtr,
        int axisCutoutCount,
        StagedSlice axisCutoutStaged,
        long subVoxelOpaquePtr,
        int subVoxelOpaqueCount,
        StagedSlice subVoxelOpaqueStaged,
        long subVoxelCutoutPtr,
        int subVoxelCutoutCount,
        StagedSlice subVoxelCutoutStaged,
        long clusterMetaPtr,
        int clusterMetaCount,
        int sectionLightEntry
    ) {
        this(
            secX, secY, secZ,
            axisOpaquePtr, axisOpaqueCount, axisOpaqueStaged,
            axisCutoutPtr, axisCutoutCount, axisCutoutStaged,
            subVoxelOpaquePtr, subVoxelOpaqueCount, subVoxelOpaqueStaged,
            subVoxelCutoutPtr, subVoxelCutoutCount, subVoxelCutoutStaged,
            clusterMetaPtr, clusterMetaCount,
            sectionLightEntry,
            axisOpaqueCount + axisCutoutCount,
            axisOpaqueCount + axisCutoutCount,
            0,
            null,
            null
        );
    }

    public SectionMeshPayload(
        int secX,
        int secY,
        int secZ,
        long axisOpaquePtr,
        int axisOpaqueCount,
        StagedSlice axisOpaqueStaged,
        long axisCutoutPtr,
        int axisCutoutCount,
        StagedSlice axisCutoutStaged,
        long subVoxelOpaquePtr,
        int subVoxelOpaqueCount,
        StagedSlice subVoxelOpaqueStaged,
        long subVoxelCutoutPtr,
        int subVoxelCutoutCount,
        StagedSlice subVoxelCutoutStaged,
        long clusterMetaPtr,
        int clusterMetaCount,
        int sectionLightEntry,
        int rawAxisQuadCount,
        int greedyAxisQuadCount,
        int axisLeafCutoutCount,
        int[] axisBucketCounts,
        float[] axisBucketBounds
    ) {
        this(
            secX, secY, secZ,
            axisOpaquePtr, axisOpaqueCount, axisOpaqueStaged,
            axisCutoutPtr, axisCutoutCount, axisCutoutStaged,
            subVoxelOpaquePtr, subVoxelOpaqueCount, subVoxelOpaqueStaged,
            subVoxelCutoutPtr, subVoxelCutoutCount, subVoxelCutoutStaged,
            clusterMetaPtr, clusterMetaCount,
            sectionLightEntry,
            null,
            rawAxisQuadCount,
            greedyAxisQuadCount,
            axisLeafCutoutCount,
            axisBucketCounts,
            axisBucketBounds
        );
    }

    public SectionMeshPayload(
        int secX,
        int secY,
        int secZ,
        long axisOpaquePtr,
        int axisOpaqueCount,
        StagedSlice axisOpaqueStaged,
        long axisCutoutPtr,
        int axisCutoutCount,
        StagedSlice axisCutoutStaged,
        long subVoxelOpaquePtr,
        int subVoxelOpaqueCount,
        StagedSlice subVoxelOpaqueStaged,
        long subVoxelCutoutPtr,
        int subVoxelCutoutCount,
        StagedSlice subVoxelCutoutStaged,
        long clusterMetaPtr,
        int clusterMetaCount,
        int sectionLightEntry,
        byte[] voxelLight4096,
        int rawAxisQuadCount,
        int greedyAxisQuadCount,
        int axisLeafCutoutCount,
        int[] axisBucketCounts,
        float[] axisBucketBounds
    ) {
        this.secX = secX;
        this.secY = secY;
        this.secZ = secZ;
        this.axisOpaquePtr = axisOpaquePtr;
        this.axisOpaqueCount = axisOpaqueCount;
        this.axisOpaqueStaged = axisOpaqueStaged;
        this.axisCutoutPtr = axisCutoutPtr;
        this.axisCutoutCount = axisCutoutCount;
        this.axisCutoutStaged = axisCutoutStaged;
        this.subVoxelOpaquePtr = subVoxelOpaquePtr;
        this.subVoxelOpaqueCount = subVoxelOpaqueCount;
        this.subVoxelOpaqueStaged = subVoxelOpaqueStaged;
        this.subVoxelCutoutPtr = subVoxelCutoutPtr;
        this.subVoxelCutoutCount = subVoxelCutoutCount;
        this.subVoxelCutoutStaged = subVoxelCutoutStaged;
        this.clusterMetaPtr = clusterMetaPtr;
        this.clusterMetaCount = clusterMetaCount;
        this.sectionLightEntry = sectionLightEntry;
        this.voxelLight4096 = voxelLight4096;
        this.rawAxisQuadCount = rawAxisQuadCount;
        this.greedyAxisQuadCount = greedyAxisQuadCount;
        this.axisLeafCutoutCount = axisLeafCutoutCount;
        this.axisBucketCounts = axisBucketCounts;
        this.axisBucketBounds = axisBucketBounds;
    }

    /**
     * Stamps the render-thread-assigned 20-bit {@code chunkSectionID} into all host off-heap
     * {@code PackedAxisQuad}, {@code SubVoxelQuad}, and {@code ClusterMeta} entries prior to DMA staging.
     */
    public void patchSectionId(int sectionId) {
        ensureOpen();
        int masked = sectionId & 0xFFFFF;
        patchAxisSectionIds(axisOpaquePtr, axisOpaqueCount, masked);
        patchAxisSectionIds(axisCutoutPtr, axisCutoutCount, masked);
        patchSubVoxelSectionIds(subVoxelOpaquePtr, subVoxelOpaqueCount, masked);
        patchSubVoxelSectionIds(subVoxelCutoutPtr, subVoxelCutoutCount, masked);
        patchTranslucentSectionIds(translucentWaterPtr, translucentWaterCount, masked);
        patchTranslucentSectionIds(translucentOitPtr, translucentOitCount, masked);
        patchTranslucentSectionIds(translucentAdditivePtr, translucentAdditiveCount, masked);
        if (clusterMetaPtr != 0L && clusterMetaCount > 0) {
            for (int i = 0; i < clusterMetaCount; i++) {
                long addr = clusterMetaPtr + (long) i * ClusterMetaLayout.SIZE_BYTES;
                MemoryUtil.memPutInt(addr + ClusterMetaLayout.OFFSET_INSTANCE_OR_CHUNK, masked);
            }
        }
    }

    public static void patchAxisSectionIds(long ptr, int count, int maskedSectionId) {
        if (ptr == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            long addr = ptr + (long) i * PackedAxisQuadLayout.SIZE_BYTES + PackedAxisQuadLayout.OFFSET_SECTION_AND_META;
            int word = MemoryUtil.memGetInt(addr);
            MemoryUtil.memPutInt(addr, (word & ~0xFFFFF) | maskedSectionId);
        }
    }

    public static void patchSubVoxelSectionIds(long ptr, int count, int maskedSectionId) {
        if (ptr == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            long addr = ptr + (long) i * SubVoxelQuadLayout.SIZE_BYTES + SubVoxelQuadLayout.OFFSET_W7;
            int word = MemoryUtil.memGetInt(addr);
            MemoryUtil.memPutInt(addr, (word & ~0xFFFFF) | maskedSectionId);
        }
    }

    public static void patchTranslucentSectionIds(long ptr, int count, int maskedSectionId) {
        if (ptr == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            long addr = ptr + (long) i * TranslucentQuadLayout.SIZE_BYTES + TranslucentQuadLayout.OFFSET_W7;
            int word = MemoryUtil.memGetInt(addr);
            MemoryUtil.memPutInt(addr, (word & ~0xFFFFF) | maskedSectionId);
        }
    }

    public int secX() {
        return secX;
    }

    public int secY() {
        return secY;
    }

    public int secZ() {
        return secZ;
    }

    public long axisOpaquePtr() {
        return axisOpaquePtr;
    }

    public int axisOpaqueCount() {
        return axisOpaqueCount;
    }

    public long axisCutoutPtr() {
        return axisCutoutPtr;
    }

    public int axisCutoutCount() {
        return axisCutoutCount;
    }

    public long subVoxelOpaquePtr() {
        return subVoxelOpaquePtr;
    }

    public int subVoxelOpaqueCount() {
        return subVoxelOpaqueCount;
    }

    public long subVoxelCutoutPtr() {
        return subVoxelCutoutPtr;
    }

    public int subVoxelCutoutCount() {
        return subVoxelCutoutCount;
    }

    public long clusterMetaPtr() {
        return clusterMetaPtr;
    }

    public int clusterMetaCount() {
        return clusterMetaCount;
    }

    public int sectionLightEntry() {
        return sectionLightEntry;
    }

    public byte[] voxelLight4096() {
        return voxelLight4096;
    }

    public long solidMaskPtr() {
        return voxelMaskPairPtr;
    }

    public long approxMaskPtr() {
        return voxelMaskPairPtr != 0L ? voxelMaskPairPtr + 520L : 0L;
    }

    public void attachVoxelMaskPairPtr(long ptr) {
        this.voxelMaskPairPtr = ptr;
    }

    public void attachTranslucentBuckets(
        long waterPtr,
        int waterCount,
        long oitPtr,
        int oitCount,
        long additivePtr,
        int additiveCount
    ) {
        this.translucentWaterPtr = waterPtr;
        this.translucentWaterCount = waterCount;
        this.translucentOitPtr = oitPtr;
        this.translucentOitCount = oitCount;
        this.translucentAdditivePtr = additivePtr;
        this.translucentAdditiveCount = additiveCount;
    }

    public long translucentWaterPtr() {
        return translucentWaterPtr;
    }

    public int translucentWaterCount() {
        return translucentWaterCount;
    }

    public long translucentOitPtr() {
        return translucentOitPtr;
    }

    public int translucentOitCount() {
        return translucentOitCount;
    }

    public long translucentAdditivePtr() {
        return translucentAdditivePtr;
    }

    public int translucentAdditiveCount() {
        return translucentAdditiveCount;
    }

    public int rawAxisQuadCount() {
        return rawAxisQuadCount;
    }

    public int greedyAxisQuadCount() {
        return greedyAxisQuadCount;
    }

    public int axisLeafCutoutCount() {
        return axisLeafCutoutCount;
    }

    public boolean hasDirectionalAxisBuckets() {
        return axisBucketCounts != null && axisBucketBounds != null;
    }

    public int axisBucketCount(int bucketIdx) {
        return axisBucketCounts != null ? axisBucketCounts[bucketIdx] : 0;
    }

    public float axisBucketMinX(int bucketIdx) {
        return axisBucketBounds[bucketIdx * 6];
    }

    public float axisBucketMinY(int bucketIdx) {
        return axisBucketBounds[bucketIdx * 6 + 1];
    }

    public float axisBucketMinZ(int bucketIdx) {
        return axisBucketBounds[bucketIdx * 6 + 2];
    }

    public float axisBucketMaxX(int bucketIdx) {
        return axisBucketBounds[bucketIdx * 6 + 3];
    }

    public float axisBucketMaxY(int bucketIdx) {
        return axisBucketBounds[bucketIdx * 6 + 4];
    }

    public float axisBucketMaxZ(int bucketIdx) {
        return axisBucketBounds[bucketIdx * 6 + 5];
    }

    public StagedSlice axisOpaqueStaged() {
        return axisOpaqueStaged;
    }

    public StagedSlice axisCutoutStaged() {
        return axisCutoutStaged;
    }

    public StagedSlice subVoxelOpaqueStaged() {
        return subVoxelOpaqueStaged;
    }

    public StagedSlice subVoxelCutoutStaged() {
        return subVoxelCutoutStaged;
    }

    public boolean hasAnyStagedSlice() {
        return axisOpaqueStaged != null
            || axisCutoutStaged != null
            || subVoxelOpaqueStaged != null
            || subVoxelCutoutStaged != null;
    }

    public int totalQuadCount() {
        return axisOpaqueCount + axisCutoutCount + subVoxelOpaqueCount + subVoxelCutoutCount;
    }

    public long hostByteSize() {
        long bytes = (long) (axisOpaqueCount + axisCutoutCount) * PackedAxisQuadLayout.SIZE_BYTES
            + (long) (subVoxelOpaqueCount + subVoxelCutoutCount) * SubVoxelQuadLayout.SIZE_BYTES
            + (long) clusterMetaCount * ClusterMetaLayout.SIZE_BYTES;
        if (voxelLight4096 != null) {
            bytes += voxelLight4096.length;
        }
        return bytes;
    }

    public boolean isEmpty() {
        return totalQuadCount() == 0
            && translucentWaterCount == 0
            && translucentOitCount == 0
            && translucentAdditiveCount == 0;
    }

    public boolean isClosed() {
        return closed;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SectionMeshPayload has already been closed");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (axisOpaquePtr != 0L) {
            MemoryUtil.nmemFree(axisOpaquePtr);
            axisOpaquePtr = 0L;
        }
        if (axisCutoutPtr != 0L) {
            MemoryUtil.nmemFree(axisCutoutPtr);
            axisCutoutPtr = 0L;
        }
        if (subVoxelOpaquePtr != 0L) {
            MemoryUtil.nmemFree(subVoxelOpaquePtr);
            subVoxelOpaquePtr = 0L;
        }
        if (subVoxelCutoutPtr != 0L) {
            MemoryUtil.nmemFree(subVoxelCutoutPtr);
            subVoxelCutoutPtr = 0L;
        }
        if (clusterMetaPtr != 0L) {
            MemoryUtil.nmemFree(clusterMetaPtr);
            clusterMetaPtr = 0L;
        }
        if (voxelLight4096 != null) {
            byte[] lightBuf = voxelLight4096;
            voxelLight4096 = null;
            returnLightBuffer(lightBuf);
        }
        if (voxelMaskPairPtr != 0L) {
            long maskPtr = voxelMaskPairPtr;
            voxelMaskPairPtr = 0L;
            returnMaskPairPtr(maskPtr);
        }
        if (translucentWaterPtr != 0L) {
            MemoryUtil.nmemFree(translucentWaterPtr);
            translucentWaterPtr = 0L;
        }
        if (translucentOitPtr != 0L) {
            MemoryUtil.nmemFree(translucentOitPtr);
            translucentOitPtr = 0L;
        }
        if (translucentAdditivePtr != 0L) {
            MemoryUtil.nmemFree(translucentAdditivePtr);
            translucentAdditivePtr = 0L;
        }
    }
}
