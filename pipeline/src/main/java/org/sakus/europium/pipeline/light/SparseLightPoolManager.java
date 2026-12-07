package org.sakus.europium.pipeline.light;

import org.sakus.europium.coregl.alloc.GpuFreeListAllocator;
import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.pipeline.section.SectionTableManager;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;
import java.util.Objects;

/**
 * C3 Sparse Light Pool manager (SPEC §4.3 + §7.1).
 *
 * <p>Manages 4 KB voxel light pages ({@code 4096} bytes = {@code 1024} {@code uint}s per page,
 * packing {@code (sky << 4) | block} indexed by {@code (y << 8) | (z << 4) | x}) backed by an
 * O(1) {@link GpuFreeListAllocator} and a CPU host mirror (so eviction averaging and partial
 * voxel updates NEVER read Write-Combining GPU memory).
 *
 * <ul>
 *   <li>Uniform sections allocate <strong>0 pages</strong> ({@code SectionInfo.lightEntry bit31 = 0}).</li>
 *   <li>Non-uniform sections allocate one 4 KB page ({@code bit31 = 1 | pageIndex}).</li>
 *   <li>When {@code maxLightPages} is exhausted, the currently paged section farthest from the
 *       camera section is evicted to its average uniform light entry ({@code bit31 = 0}) and its
 *       page is reassigned in O(1).</li>
 * </ul>
 */
public final class SparseLightPoolManager implements AutoCloseable {
    public static final int DEFAULT_MAX_LIGHT_PAGES = 24_576; // 96 MiB (< 128 MiB MAX_SSBO_BYTES)
    public static final int DEFAULT_INITIAL_PAGES = 1024;     // 4 MiB initial GPU allocation
    public static final int PAGE_VOXELS = SectionInfoLayout.PAGE_VOXELS;
    public static final int PAGE_BYTES = SectionInfoLayout.PAGE_BYTES;
    public static final int PAGE_UINTS = SectionInfoLayout.PAGE_UINTS;
    public static final long MAX_SSBO_BYTES = 128L * 1024L * 1024L;

    private final SectionTableManager sectionTable;
    private final int maxLightPages;
    private int capacityPages;

    private final GpuFreeListAllocator pageAllocator;
    private long hostPageMirrorPtr;

    private int[] sectionToPage;
    private int[] pageToSection;
    private int[] pagedSectionIds;
    private int[] sectionToPagedDenseIdx;
    private int pagedSectionCount;

    private boolean[] dirtyPageFlags;
    private int[] dirtyPageMinUint;
    private int[] dirtyPageMaxUint;
    private int[] dirtyPageList;
    private int dirtyPageCount;

    private long lightEvictionCount;
    private long lightUpdateCount;

    private final ExplicitFlushRingBuffer.Allocation stagingAlloc = new ExplicitFlushRingBuffer.Allocation();
    private boolean closed;

    public SparseLightPoolManager(SectionTableManager sectionTable) {
        this(sectionTable, DEFAULT_MAX_LIGHT_PAGES, Math.min(DEFAULT_MAX_LIGHT_PAGES, DEFAULT_INITIAL_PAGES));
    }

    public SparseLightPoolManager(SectionTableManager sectionTable, int maxLightPages) {
        this(sectionTable, maxLightPages, Math.min(maxLightPages, DEFAULT_INITIAL_PAGES));
    }

    public SparseLightPoolManager(SectionTableManager sectionTable, int maxLightPages, int initialPages) {
        this.sectionTable = Objects.requireNonNull(sectionTable, "sectionTable");
        if (maxLightPages <= 0 || (long) maxLightPages * PAGE_BYTES > MAX_SSBO_BYTES) {
            throw new IllegalArgumentException(
                "maxLightPages must be in [1, " + (MAX_SSBO_BYTES / PAGE_BYTES) + "], got " + maxLightPages
            );
        }
        if (initialPages <= 0 || initialPages > maxLightPages) {
            throw new IllegalArgumentException(
                "initialPages must be in [1, " + maxLightPages + "], got " + initialPages
            );
        }
        this.maxLightPages = maxLightPages;
        this.capacityPages = initialPages;
        this.pageAllocator = new GpuFreeListAllocator(initialPages);
        this.hostPageMirrorPtr = MemoryUtil.nmemCalloc(initialPages, PAGE_BYTES);
        if (this.hostPageMirrorPtr == 0L) {
            throw new OutOfMemoryError("Failed to allocate SparseLightPool host mirror (" + initialPages + " pages)");
        }

        int secCap = sectionTable.maxSections() + 1;
        this.sectionToPage = new int[secCap];
        Arrays.fill(this.sectionToPage, -1);
        this.sectionToPagedDenseIdx = new int[secCap];
        Arrays.fill(this.sectionToPagedDenseIdx, -1);
        this.pagedSectionIds = new int[initialPages];

        this.pageToSection = new int[initialPages];
        this.dirtyPageFlags = new boolean[initialPages];
        this.dirtyPageMinUint = new int[initialPages];
        this.dirtyPageMaxUint = new int[initialPages];
        this.dirtyPageList = new int[initialPages];
    }

    /**
     * Updates light data for {@code sectionId} from a 4096-byte array (packed {@code (sky << 4) | block}
     * at index {@code (y << 8) | (z << 4) | x}). Uniform sections hold 0 pages; non-uniform sections
     * allocate or reuse a 4 KB page, evicting the farthest paged section from {@code (camSecX, camSecY, camSecZ)}
     * if {@code maxLightPages} is full.
     */
    public void updateSectionLight(int sectionId, byte[] voxel4096, int camSecX, int camSecY, int camSecZ) {
        ensureOpen();
        Objects.requireNonNull(voxel4096, "voxel4096");
        if (voxel4096.length != PAGE_VOXELS) {
            throw new IllegalArgumentException("voxel4096 must have length 4096, got " + voxel4096.length);
        }
        if (!sectionTable.isSectionLoaded(sectionId)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not loaded");
        }
        ensureSectionCapacity(sectionTable.maxSections());

        byte first = voxel4096[0];
        boolean uniform = true;
        for (int i = 1; i < PAGE_VOXELS; i++) {
            if (voxel4096[i] != first) {
                uniform = false;
                break;
            }
        }

        if (uniform) {
            freePageForSection(sectionId);
            int sky = SectionInfoLayout.decodeSkyFromByte(first);
            int block = SectionInfoLayout.decodeBlockFromByte(first);
            sectionTable.updateLightEntry(sectionId, SectionInfoLayout.encodeUniformLightEntry(sky, block));
            lightUpdateCount++;
            return;
        }

        int existingPage = sectionToPage[sectionId];
        boolean newlyAllocated = existingPage < 0;
        int pageIdx = newlyAllocated ? allocatePageForSection(sectionId, camSecX, camSecY, camSecZ) : existingPage;
        long pageAddr = hostPageMirrorPtr + (long) pageIdx * PAGE_BYTES;

        if (newlyAllocated) {
            for (int u = 0; u < PAGE_UINTS; u++) {
                int base = u << 2;
                int word = packLittleEndianUint(
                    voxel4096[base],
                    voxel4096[base + 1],
                    voxel4096[base + 2],
                    voxel4096[base + 3]
                );
                MemoryUtil.memPutInt(pageAddr + (long) u * 4L, word);
            }
            markPageDirtySpan(pageIdx, 0, PAGE_UINTS);
        } else {
            int minDirty = PAGE_UINTS;
            int maxDirty = 0;
            for (int u = 0; u < PAGE_UINTS; u++) {
                int base = u << 2;
                int word = packLittleEndianUint(
                    voxel4096[base],
                    voxel4096[base + 1],
                    voxel4096[base + 2],
                    voxel4096[base + 3]
                );
                long wordAddr = pageAddr + (long) u * 4L;
                if (MemoryUtil.memGetInt(wordAddr) != word) {
                    MemoryUtil.memPutInt(wordAddr, word);
                    if (u < minDirty) {
                        minDirty = u;
                    }
                    if (u + 1 > maxDirty) {
                        maxDirty = u + 1;
                    }
                }
            }
            if (minDirty < maxDirty) {
                markPageDirtySpan(pageIdx, minDirty, maxDirty);
            }
        }

        sectionTable.updateLightEntry(sectionId, SectionInfoLayout.encodePageLightEntry(pageIdx));
        lightUpdateCount++;
    }

    /**
     * Transitions {@code sectionId} to a uniform light entry ({@code bit31 = 0}) and frees any held 4 KB page.
     */
    public void setUniformSectionLight(int sectionId, int skyLight, int blockLight) {
        ensureOpen();
        if (!sectionTable.isSectionLoaded(sectionId)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not loaded");
        }
        ensureSectionCapacity(sectionTable.maxSections());
        freePageForSection(sectionId);
        sectionTable.updateLightEntry(sectionId, SectionInfoLayout.encodeUniformLightEntry(skyLight, blockLight));
        lightUpdateCount++;
    }

    /**
     * Updates a single voxel {@code (lx, ly, lz)} in {@code sectionId} without triggering a mesh rebuild.
     * For already-paged sections, only the affected 4-byte {@code uint} word is queued for DMA upload.
     */
    public void updateVoxelLight(
        int sectionId,
        int lx,
        int ly,
        int lz,
        int skyLight,
        int blockLight,
        int camSecX,
        int camSecY,
        int camSecZ
    ) {
        ensureOpen();
        if (lx < 0 || lx > 15 || ly < 0 || ly > 15 || lz < 0 || lz > 15) {
            throw new IllegalArgumentException("Local voxel coords must be in [0, 15], got (" + lx + "," + ly + "," + lz + ")");
        }
        if (skyLight < 0 || skyLight > 15 || blockLight < 0 || blockLight > 15) {
            throw new IllegalArgumentException("Light levels must be in [0, 15], got sky=" + skyLight + ", block=" + blockLight);
        }
        if (!sectionTable.isSectionLoaded(sectionId)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not loaded");
        }
        ensureSectionCapacity(sectionTable.maxSections());

        int voxelIdx = SectionInfoLayout.voxelIndex(lx, ly, lz);
        byte newByte = SectionInfoLayout.packLightByte(skyLight, blockLight);
        int pageIdx = sectionToPage[sectionId];

        if (pageIdx < 0) {
            int curEntry = sectionTable.lightEntry(sectionId);
            byte oldByte = (byte) (curEntry & 0xFF);
            if (oldByte == newByte) {
                return;
            }
            pageIdx = allocatePageForSection(sectionId, camSecX, camSecY, camSecZ);
            long pageAddr = hostPageMirrorPtr + (long) pageIdx * PAGE_BYTES;
            MemoryUtil.memSet(pageAddr, oldByte & 0xFF, PAGE_BYTES);
            MemoryUtil.memPutByte(pageAddr + voxelIdx, newByte);
            markPageDirtySpan(pageIdx, 0, PAGE_UINTS);
            sectionTable.updateLightEntry(sectionId, SectionInfoLayout.encodePageLightEntry(pageIdx));
            lightUpdateCount++;
            return;
        }

        long pageAddr = hostPageMirrorPtr + (long) pageIdx * PAGE_BYTES;
        byte existingByte = MemoryUtil.memGetByte(pageAddr + voxelIdx);
        if (existingByte == newByte) {
            return;
        }
        MemoryUtil.memPutByte(pageAddr + voxelIdx, newByte);

        if (MemoryUtil.memGetByte(pageAddr) == newByte && isMirrorPageUniform(pageAddr, newByte)) {
            freePageForSection(sectionId);
            sectionTable.updateLightEntry(sectionId, SectionInfoLayout.encodeUniformLightEntry(skyLight, blockLight));
            lightUpdateCount++;
            return;
        }

        int uintIdx = voxelIdx >>> 2;
        markPageDirtySpan(pageIdx, uintIdx, uintIdx + 1);
        lightUpdateCount++;
    }

    /**
     * Frees any 4 KB light page held by {@code sectionId} on section unload or ring-wrap eviction.
     */
    public void onSectionUnloaded(int sectionId) {
        ensureOpen();
        if (sectionId <= SectionTableManager.UNLOADED_SECTION_ID || sectionId >= sectionToPage.length) {
            return;
        }
        freePageForSection(sectionId);
    }

    /**
     * Queues dirty byte-aligned {@code uint} spans from the host mirror into {@code staging} and {@code dma}
     * with zero heap allocations and zero WC reads.
     *
     * @return total bytes queued for DMA transfer.
     */
    public long queueDirtyUploads(
        ExplicitFlushRingBuffer staging,
        StagingDmaTransfer dma,
        GlBuffer sparseLightPoolGpuBuffer
    ) {
        ensureOpen();
        Objects.requireNonNull(staging, "staging");
        Objects.requireNonNull(dma, "dma");
        Objects.requireNonNull(sparseLightPoolGpuBuffer, "sparseLightPoolGpuBuffer");

        int count = dirtyPageCount;
        if (count == 0) {
            return 0L;
        }
        long totalBytes = 0L;
        for (int i = 0; i < count; i++) {
            int pageIdx = dirtyPageList[i];
            dirtyPageFlags[pageIdx] = false;
            int minU = dirtyPageMinUint[pageIdx];
            int maxU = dirtyPageMaxUint[pageIdx];
            dirtyPageMinUint[pageIdx] = PAGE_UINTS;
            dirtyPageMaxUint[pageIdx] = 0;
            if (pageToSection[pageIdx] == 0 || minU >= maxU) {
                continue;
            }
            long byteOffset = (long) pageIdx * PAGE_BYTES + (long) minU * 4L;
            long byteLength = (long) (maxU - minU) * 4L;
            staging.allocate((int) byteLength, 4, stagingAlloc);
            MemoryUtil.memCopy(hostPageMirrorPtr + byteOffset, stagingAlloc.writePtr, byteLength);
            dma.queueCopy(stagingAlloc.bufferOffset, sparseLightPoolGpuBuffer, byteOffset, byteLength);
            totalBytes += byteLength;
        }
        dirtyPageCount = 0;
        return totalBytes;
    }

    public long requiredDirtyStagingBytes() {
        ensureOpen();
        long sum = 0L;
        for (int i = 0; i < dirtyPageCount; i++) {
            int pageIdx = dirtyPageList[i];
            if (pageToSection[pageIdx] != 0) {
                int minU = dirtyPageMinUint[pageIdx];
                int maxU = dirtyPageMaxUint[pageIdx];
                if (minU < maxU) {
                    sum += (long) (maxU - minU) * 4L;
                }
            }
        }
        return sum;
    }

    public int allocatedLightPages() {
        return pageAllocator.allocatedCount();
    }

    public int capacityLightPages() {
        return capacityPages;
    }

    public int maxLightPages() {
        return maxLightPages;
    }

    public long bufferBytes() {
        return (long) capacityPages * PAGE_BYTES;
    }

    public long lightEvictionCount() {
        return lightEvictionCount;
    }

    public long lightUpdateCount() {
        return lightUpdateCount;
    }

    public int dirtyPageCount() {
        return dirtyPageCount;
    }

    public int pageIndexForSection(int sectionId) {
        ensureOpen();
        if (sectionId <= 0 || sectionId >= sectionToPage.length) {
            return -1;
        }
        return sectionToPage[sectionId];
    }

    public byte readHostMirrorByte(int pageIndex, int lx, int ly, int lz) {
        ensureOpen();
        if (pageIndex < 0 || pageIndex >= capacityPages) {
            throw new IndexOutOfBoundsException("pageIndex out of bounds: " + pageIndex);
        }
        int voxelIdx = SectionInfoLayout.voxelIndex(lx, ly, lz);
        return MemoryUtil.memGetByte(hostPageMirrorPtr + (long) pageIndex * PAGE_BYTES + voxelIdx);
    }

    private int allocatePageForSection(int sectionId, int camSecX, int camSecY, int camSecZ) {
        int pageIdx = pageAllocator.allocate();
        if (pageIdx == GpuFreeListAllocator.INVALID_INDEX) {
            if (capacityPages < maxLightPages) {
                growPageCapacity();
                pageIdx = pageAllocator.allocate();
            } else {
                evictFarthestSection(camSecX, camSecY, camSecZ);
                pageIdx = pageAllocator.allocate();
            }
            if (pageIdx == GpuFreeListAllocator.INVALID_INDEX) {
                throw new IllegalStateException("SparseLightPoolManager failed to allocate a light page");
            }
        }

        sectionToPage[sectionId] = pageIdx;
        pageToSection[pageIdx] = sectionId;
        int denseIdx = pagedSectionCount++;
        if (denseIdx >= pagedSectionIds.length) {
            pagedSectionIds = Arrays.copyOf(pagedSectionIds, Math.max(pagedSectionIds.length * 2, denseIdx + 1));
        }
        pagedSectionIds[denseIdx] = sectionId;
        sectionToPagedDenseIdx[sectionId] = denseIdx;
        return pageIdx;
    }

    private void freePageForSection(int sectionId) {
        if (sectionId <= 0 || sectionId >= sectionToPage.length) {
            return;
        }
        int pageIdx = sectionToPage[sectionId];
        if (pageIdx < 0) {
            return;
        }
        sectionToPage[sectionId] = -1;
        pageToSection[pageIdx] = 0;

        int denseIdx = sectionToPagedDenseIdx[sectionId];
        if (denseIdx >= 0) {
            int lastIdx = --pagedSectionCount;
            if (denseIdx != lastIdx) {
                int movedSecId = pagedSectionIds[lastIdx];
                pagedSectionIds[denseIdx] = movedSecId;
                sectionToPagedDenseIdx[movedSecId] = denseIdx;
            }
            sectionToPagedDenseIdx[sectionId] = -1;
        }
        pageAllocator.free(pageIdx);
    }

    private void evictFarthestSection(int camSecX, int camSecY, int camSecZ) {
        if (pagedSectionCount <= 0) {
            throw new IllegalStateException("Cannot evict from empty SparseLightPoolManager");
        }
        int farthestSecId = -1;
        long maxDistSq = -1L;
        for (int i = 0; i < pagedSectionCount; i++) {
            int secId = pagedSectionIds[i];
            long dx = (long) sectionTable.sectionCoordX(secId) - camSecX;
            long dy = (long) sectionTable.sectionCoordY(secId) - camSecY;
            long dz = (long) sectionTable.sectionCoordZ(secId) - camSecZ;
            long distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > maxDistSq) {
                maxDistSq = distSq;
                farthestSecId = secId;
            }
        }
        if (farthestSecId <= 0) {
            throw new IllegalStateException("No valid paged section found for eviction");
        }

        int evictedPage = sectionToPage[farthestSecId];
        long pageAddr = hostPageMirrorPtr + (long) evictedPage * PAGE_BYTES;
        long skySum = 0L;
        long blockSum = 0L;
        for (int i = 0; i < PAGE_VOXELS; i++) {
            int b = MemoryUtil.memGetByte(pageAddr + i) & 0xFF;
            skySum += (b >>> 4) & 0xF;
            blockSum += b & 0xF;
        }
        int avgSky = (int) ((skySum + (PAGE_VOXELS >>> 1)) / PAGE_VOXELS);
        int avgBlock = (int) ((blockSum + (PAGE_VOXELS >>> 1)) / PAGE_VOXELS);

        freePageForSection(farthestSecId);
        sectionTable.updateLightEntry(farthestSecId, SectionInfoLayout.encodeUniformLightEntry(avgSky, avgBlock));
        lightEvictionCount++;
    }

    private void growPageCapacity() {
        int oldCap = capacityPages;
        int newCap = Math.min(maxLightPages, oldCap * 2);
        if (newCap <= oldCap) {
            return;
        }
        long oldBytes = (long) oldCap * PAGE_BYTES;
        long newBytes = (long) newCap * PAGE_BYTES;
        long newPtr = MemoryUtil.nmemRealloc(hostPageMirrorPtr, newBytes);
        if (newPtr == 0L) {
            throw new OutOfMemoryError("Failed to grow SparseLightPool host mirror to " + newBytes + " bytes");
        }
        MemoryUtil.memSet(newPtr + oldBytes, 0, newBytes - oldBytes);
        this.hostPageMirrorPtr = newPtr;

        this.pageToSection = Arrays.copyOf(pageToSection, newCap);
        this.dirtyPageFlags = Arrays.copyOf(dirtyPageFlags, newCap);
        this.dirtyPageMinUint = Arrays.copyOf(dirtyPageMinUint, newCap);
        this.dirtyPageMaxUint = Arrays.copyOf(dirtyPageMaxUint, newCap);
        this.dirtyPageList = Arrays.copyOf(dirtyPageList, newCap);
        this.pageAllocator.growCapacity(newCap);
        this.capacityPages = newCap;
    }

    private void ensureSectionCapacity(int maxSections) {
        int needed = maxSections + 1;
        if (needed <= sectionToPage.length) {
            return;
        }
        int oldLen = sectionToPage.length;
        int[] nextPages = Arrays.copyOf(sectionToPage, needed);
        Arrays.fill(nextPages, oldLen, needed, -1);
        this.sectionToPage = nextPages;

        int[] nextDense = Arrays.copyOf(sectionToPagedDenseIdx, needed);
        Arrays.fill(nextDense, oldLen, needed, -1);
        this.sectionToPagedDenseIdx = nextDense;
    }

    private void markPageDirtySpan(int pageIdx, int minUint, int maxUint) {
        if (!dirtyPageFlags[pageIdx]) {
            dirtyPageFlags[pageIdx] = true;
            dirtyPageMinUint[pageIdx] = minUint;
            dirtyPageMaxUint[pageIdx] = maxUint;
            dirtyPageList[dirtyPageCount++] = pageIdx;
        } else {
            if (minUint < dirtyPageMinUint[pageIdx]) {
                dirtyPageMinUint[pageIdx] = minUint;
            }
            if (maxUint > dirtyPageMaxUint[pageIdx]) {
                dirtyPageMaxUint[pageIdx] = maxUint;
            }
        }
    }

    private static boolean isMirrorPageUniform(long pageAddr, byte targetByte) {
        int b = targetByte & 0xFF;
        long pattern = (b * 0x0101_0101_0101_0101L);
        for (int i = 0; i < PAGE_BYTES; i += 8) {
            if (MemoryUtil.memGetLong(pageAddr + i) != pattern) {
                return false;
            }
        }
        return true;
    }

    private static int packLittleEndianUint(byte b0, byte b1, byte b2, byte b3) {
        return (b0 & 0xFF)
            | ((b1 & 0xFF) << 8)
            | ((b2 & 0xFF) << 16)
            | ((b3 & 0xFF) << 24);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SparseLightPoolManager is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            if (hostPageMirrorPtr != 0L) {
                MemoryUtil.nmemFree(hostPageMirrorPtr);
                hostPageMirrorPtr = 0L;
            }
        }
    }
}
