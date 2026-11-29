package com.irisoptimize.bridge.meshing;

import com.irisoptimize.coregl.layout.ClusterMetaLayout;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.coregl.layout.SubVoxelQuadLayout;
import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap CPU-side extracted geometry payload for a single 16x16x16 chunk section.
 *
 * <p>Allocated exclusively in standard host off-heap memory (never Write-Combining GPU memory and
 * with zero OpenGL calls on worker threads) and deterministically freed via {@link #close()}.
 */
public final class SectionMeshPayload implements AutoCloseable {
    private final int secX;
    private final int secY;
    private final int secZ;

    private long axisOpaquePtr;
    private final int axisOpaqueCount;

    private long axisCutoutPtr;
    private final int axisCutoutCount;

    private long subVoxelOpaquePtr;
    private final int subVoxelOpaqueCount;

    private long subVoxelCutoutPtr;
    private final int subVoxelCutoutCount;

    private long clusterMetaPtr;
    private final int clusterMetaCount;
    private final int sectionLightEntry;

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
        this.secX = secX;
        this.secY = secY;
        this.secZ = secZ;
        this.axisOpaquePtr = axisOpaquePtr;
        this.axisOpaqueCount = axisOpaqueCount;
        this.axisCutoutPtr = axisCutoutPtr;
        this.axisCutoutCount = axisCutoutCount;
        this.subVoxelOpaquePtr = subVoxelOpaquePtr;
        this.subVoxelOpaqueCount = subVoxelOpaqueCount;
        this.subVoxelCutoutPtr = subVoxelCutoutPtr;
        this.subVoxelCutoutCount = subVoxelCutoutCount;
        this.clusterMetaPtr = clusterMetaPtr;
        this.clusterMetaCount = clusterMetaCount;
        this.sectionLightEntry = sectionLightEntry;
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
        for (int i = 0; i < clusterMetaCount; i++) {
            long addr = clusterMetaPtr + (long) i * ClusterMetaLayout.SIZE_BYTES;
            MemoryUtil.memPutInt(addr + ClusterMetaLayout.OFFSET_INSTANCE_OR_CHUNK, masked);
        }
    }

    private static void patchAxisSectionIds(long ptr, int count, int maskedSectionId) {
        if (ptr == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            long addr = ptr + (long) i * PackedAxisQuadLayout.SIZE_BYTES + PackedAxisQuadLayout.OFFSET_SECTION_AND_META;
            int word = MemoryUtil.memGetInt(addr);
            MemoryUtil.memPutInt(addr, (word & ~0xFFFFF) | maskedSectionId);
        }
    }

    private static void patchSubVoxelSectionIds(long ptr, int count, int maskedSectionId) {
        if (ptr == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            long addr = ptr + (long) i * SubVoxelQuadLayout.SIZE_BYTES + SubVoxelQuadLayout.OFFSET_W7;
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

    public int totalQuadCount() {
        return axisOpaqueCount + axisCutoutCount + subVoxelOpaqueCount + subVoxelCutoutCount;
    }

    public boolean isEmpty() {
        return totalQuadCount() == 0;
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
    }
}
