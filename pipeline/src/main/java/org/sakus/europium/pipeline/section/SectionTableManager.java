package org.sakus.europium.pipeline.section;

import org.sakus.europium.coregl.alloc.GpuFreeListAllocator;
import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.dsa.GlTexture3D;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.IntConsumer;

/**
 * C5 Integer Section-Origin {@code SectionTableBuffer} manager (SPEC C3 + C5 + §7.1).
 *
 * <p>Maintains a power-of-2 3D ring {@code SectionGrid} mapping world section coordinates
 * {@code (secX, secY, secZ)} to 20-bit {@code chunkSectionID}s ({@code 1..1_048_575}, {@code 0} = unloaded),
 * an off-heap {@code SectionInfo[]} mirror (16 bytes per section: {@code ivec3 origin, uint lightEntry}),
 * and zero-allocation dirty tracking for Pass 1 {@link StagingDmaTransfer} uploads.
 *
 * <p>Static sections stay in section-local coordinates and are NEVER rewritten when the camera moves.
 */
public final class SectionTableManager implements AutoCloseable {
    public static final int UNLOADED_SECTION_ID = 0;
    public static final int MAX_SECTION_ID = 0xFFFFF; // 20-bit max (1,048,575)
    public static final int DEFAULT_MAX_SECTIONS = 32_768;
    public static final int DEFAULT_GRID_SIZE_XZ = 128;
    public static final int DEFAULT_GRID_SIZE_Y = 64;

    private int maxSections;
    private final int gridSizeX;
    private final int gridSizeY;
    private final int gridSizeZ;
    private final int maskX;
    private final int maskY;
    private final int maskZ;
    private final int shiftX;
    private final int shiftZ;

    private final GpuFreeListAllocator idAllocator;
    private long sectionInfoBasePtr;
    private long sectionInfoBufferBytes;

    private final int[] gridSectionIds;
    private final int[] gridSecX;
    private final int[] gridSecY;
    private final int[] gridSecZ;

    private int[] sectionToGridCell;
    private int[] loadedSectionIds;
    private int[] sectionIdToDenseIndex;
    private int loadedSectionListCount;
    private int[] dirtySectionIds;
    private boolean[] dirtySectionFlags;
    private int dirtySectionCount;

    private int[] dirtyGridCells;
    private final boolean[] dirtyGridFlags;
    private int dirtyGridCount;
    private long gridUploadScratchPtr;

    private IntConsumer evictionListener;
    private IntConsumer unloadListener;
    private final ExplicitFlushRingBuffer.Allocation stagingAlloc = new ExplicitFlushRingBuffer.Allocation();
    private boolean closed;

    public SectionTableManager() {
        this(DEFAULT_MAX_SECTIONS, DEFAULT_GRID_SIZE_XZ, DEFAULT_GRID_SIZE_Y, DEFAULT_GRID_SIZE_XZ);
    }

    public SectionTableManager(int maxSections, int gridSizeX, int gridSizeY, int gridSizeZ) {
        if (maxSections <= 0 || maxSections > MAX_SECTION_ID) {
            throw new IllegalArgumentException(
                "maxSections must be in [1, " + MAX_SECTION_ID + "], got " + maxSections
            );
        }
        validatePowerOfTwo(gridSizeX, "gridSizeX");
        validatePowerOfTwo(gridSizeY, "gridSizeY");
        validatePowerOfTwo(gridSizeZ, "gridSizeZ");

        this.maxSections = maxSections;
        this.gridSizeX = gridSizeX;
        this.gridSizeY = gridSizeY;
        this.gridSizeZ = gridSizeZ;
        this.maskX = gridSizeX - 1;
        this.maskY = gridSizeY - 1;
        this.maskZ = gridSizeZ - 1;
        this.shiftX = Integer.numberOfTrailingZeros(gridSizeX);
        this.shiftZ = Integer.numberOfTrailingZeros(gridSizeZ);

        this.idAllocator = new GpuFreeListAllocator(maxSections);
        this.sectionInfoBufferBytes = (long) (maxSections + 1) * SectionInfoLayout.SIZE_BYTES;
        this.sectionInfoBasePtr = MemoryUtil.nmemCalloc(maxSections + 1L, SectionInfoLayout.SIZE_BYTES);
        if (this.sectionInfoBasePtr == 0L) {
            throw new OutOfMemoryError("Failed to allocate off-heap SectionInfo mirror buffer");
        }

        int totalCells = Math.multiplyExact(Math.multiplyExact(gridSizeX, gridSizeY), gridSizeZ);
        this.gridSectionIds = new int[totalCells];
        this.gridSecX = new int[totalCells];
        this.gridSecY = new int[totalCells];
        this.gridSecZ = new int[totalCells];

        this.sectionToGridCell = new int[maxSections + 1];
        Arrays.fill(this.sectionToGridCell, -1);

        this.loadedSectionIds = new int[maxSections];
        this.sectionIdToDenseIndex = new int[maxSections + 1];
        Arrays.fill(this.sectionIdToDenseIndex, -1);

        this.dirtySectionIds = new int[maxSections + 1];
        this.dirtySectionFlags = new boolean[maxSections + 1];

        this.dirtyGridCells = new int[Math.min(totalCells, Math.max(1024, maxSections))];
        this.dirtyGridFlags = new boolean[totalCells];
        this.gridUploadScratchPtr = MemoryUtil.nmemAlloc(4L);
        if (this.gridUploadScratchPtr == 0L) {
            MemoryUtil.nmemFree(this.sectionInfoBasePtr);
            throw new OutOfMemoryError("Failed to allocate 4-byte off-heap SectionGrid upload scratch");
        }
    }

    public void setEvictionListener(IntConsumer listener) {
        this.evictionListener = listener;
    }

    public void setUnloadListener(IntConsumer listener) {
        this.unloadListener = listener;
    }

    /**
     * Loads or updates a 16x16x16 section at section coordinates {@code (secX, secY, secZ)}.
     *
     * @return allocated 20-bit {@code chunkSectionID} in {@code [1, maxSections]}.
     */
    public int loadSection(int secX, int secY, int secZ, int lightEntry) {
        ensureOpen();
        int cell = gridCellIndex(secX, secY, secZ);
        int existingId = gridSectionIds[cell];
        if (existingId != UNLOADED_SECTION_ID) {
            if (gridSecX[cell] == secX && gridSecY[cell] == secY && gridSecZ[cell] == secZ) {
                long addr = entryAddr(existingId);
                if (SectionInfoLayout.readLightEntry(addr) != lightEntry) {
                    SectionInfoLayout.write(addr, secX << 4, secY << 4, secZ << 4, lightEntry);
                    markSectionDirty(existingId);
                }
                return existingId;
            }
            // Ring-grid wrap collision: notify listener to reclaim geometry BEFORE evicting section ID.
            if (evictionListener != null) {
                evictionListener.accept(existingId);
            }
            unloadSectionById(existingId);
        }

        int slot = idAllocator.allocate();
        if (slot == GpuFreeListAllocator.INVALID_INDEX) {
            growCapacity();
            slot = idAllocator.allocate();
            if (slot == GpuFreeListAllocator.INVALID_INDEX) {
                throw new IllegalStateException("SectionTableManager exhausted all " + maxSections + " section IDs");
            }
        }
        int sectionId = slot + 1;
        gridSectionIds[cell] = sectionId;
        gridSecX[cell] = secX;
        gridSecY[cell] = secY;
        gridSecZ[cell] = secZ;
        sectionToGridCell[sectionId] = cell;

        int denseIdx = loadedSectionListCount++;
        loadedSectionIds[denseIdx] = sectionId;
        sectionIdToDenseIndex[sectionId] = denseIdx;

        SectionInfoLayout.write(entryAddr(sectionId), secX << 4, secY << 4, secZ << 4, lightEntry);
        markSectionDirty(sectionId);
        markGridCellDirty(cell);
        return sectionId;
    }

    /**
     * Updates only {@code lightEntry} for an already loaded section without altering its origin.
     */
    public void updateLightEntry(int sectionId, int lightEntry) {
        ensureOpen();
        validateLoadedSectionId(sectionId);
        long addr = entryAddr(sectionId);
        if (SectionInfoLayout.readLightEntry(addr) != lightEntry) {
            MemoryUtil.memPutInt(addr + SectionInfoLayout.OFFSET_LIGHT_ENTRY, lightEntry);
            markSectionDirty(sectionId);
        }
    }

    /**
     * Unloads the section at {@code (secX, secY, secZ)} if present.
     *
     * @return {@code true} if a matching loaded section was unloaded.
     */
    public boolean unloadSection(int secX, int secY, int secZ) {
        ensureOpen();
        int cell = gridCellIndex(secX, secY, secZ);
        int sectionId = gridSectionIds[cell];
        if (sectionId == UNLOADED_SECTION_ID) {
            return false;
        }
        if (gridSecX[cell] != secX || gridSecY[cell] != secY || gridSecZ[cell] != secZ) {
            return false;
        }
        unloadSectionById(sectionId);
        return true;
    }

    /**
     * Unloads a section by its 20-bit {@code chunkSectionID} and returns its ID to the free-list.
     */
    public void unloadSectionById(int sectionId) {
        ensureOpen();
        validateLoadedSectionId(sectionId);
        if (unloadListener != null) {
            unloadListener.accept(sectionId);
        }
        int cell = sectionToGridCell[sectionId];
        if (cell >= 0 && gridSectionIds[cell] == sectionId) {
            gridSectionIds[cell] = UNLOADED_SECTION_ID;
            gridSecX[cell] = 0;
            gridSecY[cell] = 0;
            gridSecZ[cell] = 0;
            markGridCellDirty(cell);
        }
        sectionToGridCell[sectionId] = -1;
        int denseIdx = sectionIdToDenseIndex[sectionId];
        if (denseIdx >= 0) {
            int lastIdx = --loadedSectionListCount;
            if (denseIdx != lastIdx) {
                int movedId = loadedSectionIds[lastIdx];
                loadedSectionIds[denseIdx] = movedId;
                sectionIdToDenseIndex[movedId] = denseIdx;
            }
            sectionIdToDenseIndex[sectionId] = -1;
        }
        SectionInfoLayout.write(entryAddr(sectionId), 0, 0, 0, 0);
        markSectionDirty(sectionId);
        idAllocator.free(sectionId - 1);
    }

    /**
     * Looks up the loaded 20-bit {@code chunkSectionID} for {@code (secX, secY, secZ)},
     * or {@link #UNLOADED_SECTION_ID} ({@code 0}) if not currently loaded.
     */
    public int getSectionId(int secX, int secY, int secZ) {
        ensureOpen();
        int cell = gridCellIndex(secX, secY, secZ);
        int id = gridSectionIds[cell];
        if (id != UNLOADED_SECTION_ID && gridSecX[cell] == secX && gridSecY[cell] == secY && gridSecZ[cell] == secZ) {
            return id;
        }
        return UNLOADED_SECTION_ID;
    }

    public boolean isSectionLoaded(int sectionId) {
        ensureOpen();
        if (sectionId <= UNLOADED_SECTION_ID || sectionId > maxSections) {
            return false;
        }
        return idAllocator.isAllocated(sectionId - 1);
    }

    public int gridCellIndex(int secX, int secY, int secZ) {
        int gx = secX & maskX;
        int gy = secY & maskY;
        int gz = secZ & maskZ;
        return (gy << (shiftX + shiftZ)) | (gz << shiftX) | gx;
    }

    /**
     * Queues dirty 16-byte {@code SectionInfo} records into {@code staging} and {@code dma}
     * with zero heap allocations. Does nothing when no sections changed.
     *
     * @return number of dirty {@code SectionInfo} entries queued for DMA transfer.
     */
    public int queueDirtyUploads(
        ExplicitFlushRingBuffer staging,
        StagingDmaTransfer dma,
        GlBuffer sectionTableGpuBuffer
    ) {
        ensureOpen();
        Objects.requireNonNull(staging, "staging");
        Objects.requireNonNull(dma, "dma");
        Objects.requireNonNull(sectionTableGpuBuffer, "sectionTableGpuBuffer");

        int count = dirtySectionCount;
        if (count == 0) {
            return 0;
        }
        for (int i = 0; i < count; i++) {
            int sectionId = dirtySectionIds[i];
            dirtySectionFlags[sectionId] = false;
            long byteOffset = (long) sectionId * SectionInfoLayout.SIZE_BYTES;
            staging.allocate(SectionInfoLayout.SIZE_BYTES, SectionInfoLayout.ALIGNMENT, stagingAlloc);
            MemoryUtil.memCopy(
                sectionInfoBasePtr + byteOffset,
                stagingAlloc.writePtr,
                SectionInfoLayout.SIZE_BYTES
            );
            dma.queueCopy(stagingAlloc.bufferOffset, sectionTableGpuBuffer, byteOffset, SectionInfoLayout.SIZE_BYTES);
        }
        dirtySectionCount = 0;
        return count;
    }

    public int originBlockX(int sectionId) {
        ensureOpen();
        validateSectionIdRange(sectionId);
        return SectionInfoLayout.readOriginX(entryAddr(sectionId));
    }

    public int originBlockY(int sectionId) {
        ensureOpen();
        validateSectionIdRange(sectionId);
        return SectionInfoLayout.readOriginY(entryAddr(sectionId));
    }

    public int originBlockZ(int sectionId) {
        ensureOpen();
        validateSectionIdRange(sectionId);
        return SectionInfoLayout.readOriginZ(entryAddr(sectionId));
    }

    public int lightEntry(int sectionId) {
        ensureOpen();
        validateSectionIdRange(sectionId);
        return SectionInfoLayout.readLightEntry(entryAddr(sectionId));
    }

    public int dirtyCount() {
        return dirtySectionCount;
    }

    public int loadedSectionCount() {
        return loadedSectionListCount;
    }

    public int loadedSectionIdAt(int idx) {
        ensureOpen();
        if (idx < 0 || idx >= loadedSectionListCount) {
            throw new IndexOutOfBoundsException("loaded section idx out of range [0, " + loadedSectionListCount + "): " + idx);
        }
        return loadedSectionIds[idx];
    }

    public int sectionCoordX(int sectionId) {
        return originBlockX(sectionId) >> 4;
    }

    public int sectionCoordY(int sectionId) {
        return originBlockY(sectionId) >> 4;
    }

    public int sectionCoordZ(int sectionId) {
        return originBlockZ(sectionId) >> 4;
    }

    public int maxSections() {
        return maxSections;
    }

    public long sectionInfoBufferBytes() {
        return sectionInfoBufferBytes;
    }

    public long offHeapBaseAddress() {
        return sectionInfoBasePtr;
    }

    public int gridSizeX() {
        return gridSizeX;
    }

    public int gridSizeY() {
        return gridSizeY;
    }

    public int gridSizeZ() {
        return gridSizeZ;
    }

    public int maskX() {
        return maskX;
    }

    public int maskY() {
        return maskY;
    }

    public int maskZ() {
        return maskZ;
    }

    public int dirtyGridCount() {
        return dirtyGridCount;
    }

    public int gridCellSectionId(int cell) {
        return gridSectionIds[cell];
    }

    public int gridCellX(int cell) {
        return cell & maskX;
    }

    public int gridCellY(int cell) {
        return (cell >>> (shiftX + shiftZ)) & maskY;
    }

    public int gridCellZ(int cell) {
        return (cell >>> shiftX) & maskZ;
    }

    /**
     * Uploads all dirty {@code SectionGrid} cells into the GPU {@link GlTexture3D} ({@code GL_R32UI})
     * with zero heap allocations.
     *
     * @return number of dirty grid cells uploaded.
     */
    public int syncDirtyGridCellsToTexture(GlTexture3D gridTexture) {
        ensureOpen();
        Objects.requireNonNull(gridTexture, "gridTexture");
        int count = dirtyGridCount;
        if (count == 0) {
            return 0;
        }
        for (int i = 0; i < count; i++) {
            int cell = dirtyGridCells[i];
            dirtyGridFlags[cell] = false;
            int gx = cell & maskX;
            int gz = (cell >>> shiftX) & maskZ;
            int gy = (cell >>> (shiftX + shiftZ)) & maskY;
            MemoryUtil.memPutInt(gridUploadScratchPtr, gridSectionIds[cell]);
            gridTexture.uploadSubImage(
                0,
                gx,
                gy,
                gz,
                1,
                1,
                1,
                GL30C.GL_RED_INTEGER,
                GL11C.GL_UNSIGNED_INT,
                gridUploadScratchPtr
            );
        }
        dirtyGridCount = 0;
        return count;
    }

    public void clearDirtyGridCellsForReset() {
        ensureOpen();
        for (int i = 0; i < dirtyGridCount; i++) {
            dirtyGridFlags[dirtyGridCells[i]] = false;
        }
        dirtyGridCount = 0;
    }

    private void growCapacity() {
        if (maxSections >= MAX_SECTION_ID) {
            throw new IllegalStateException("SectionTableManager exhausted all " + MAX_SECTION_ID + " section IDs");
        }
        int oldMax = maxSections;
        int newMax = (int) Math.min((long) MAX_SECTION_ID, (long) oldMax * 2L);
        long oldBytes = (long) (oldMax + 1) * SectionInfoLayout.SIZE_BYTES;
        long newBytes = (long) (newMax + 1) * SectionInfoLayout.SIZE_BYTES;
        long newPtr = MemoryUtil.nmemRealloc(sectionInfoBasePtr, newBytes);
        if (newPtr == 0L) {
            throw new OutOfMemoryError("Failed to grow off-heap SectionInfo mirror buffer to " + newBytes + " bytes");
        }
        MemoryUtil.memSet(newPtr + oldBytes, 0, newBytes - oldBytes);
        this.sectionInfoBasePtr = newPtr;
        this.sectionInfoBufferBytes = newBytes;

        int[] nextSectionToGridCell = Arrays.copyOf(sectionToGridCell, newMax + 1);
        Arrays.fill(nextSectionToGridCell, oldMax + 1, newMax + 1, -1);
        this.sectionToGridCell = nextSectionToGridCell;

        this.loadedSectionIds = Arrays.copyOf(loadedSectionIds, newMax);
        int[] nextDense = Arrays.copyOf(sectionIdToDenseIndex, newMax + 1);
        Arrays.fill(nextDense, oldMax + 1, newMax + 1, -1);
        this.sectionIdToDenseIndex = nextDense;

        this.dirtySectionIds = Arrays.copyOf(dirtySectionIds, newMax + 1);
        this.dirtySectionFlags = Arrays.copyOf(dirtySectionFlags, newMax + 1);
        this.idAllocator.growCapacity(newMax);
        this.maxSections = newMax;
    }

    private void markSectionDirty(int sectionId) {
        if (!dirtySectionFlags[sectionId]) {
            dirtySectionFlags[sectionId] = true;
            dirtySectionIds[dirtySectionCount++] = sectionId;
        }
    }

    private void markGridCellDirty(int cell) {
        if (!dirtyGridFlags[cell]) {
            dirtyGridFlags[cell] = true;
            if (dirtyGridCount >= dirtyGridCells.length) {
                int newCap = Math.min(gridSectionIds.length, dirtyGridCells.length << 1);
                dirtyGridCells = Arrays.copyOf(dirtyGridCells, newCap);
            }
            dirtyGridCells[dirtyGridCount++] = cell;
        }
    }

    private long entryAddr(int sectionId) {
        return sectionInfoBasePtr + (long) sectionId * SectionInfoLayout.SIZE_BYTES;
    }

    private void validateSectionIdRange(int sectionId) {
        if (sectionId <= UNLOADED_SECTION_ID || sectionId > maxSections) {
            throw new IndexOutOfBoundsException("sectionId out of range [1, " + maxSections + "]: " + sectionId);
        }
    }

    private void validateLoadedSectionId(int sectionId) {
        validateSectionIdRange(sectionId);
        if (!idAllocator.isAllocated(sectionId - 1)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not currently loaded");
        }
    }

    private static void validatePowerOfTwo(int value, String label) {
        if (value <= 0 || (value & (value - 1)) != 0) {
            throw new IllegalArgumentException(label + " must be a power of 2, got " + value);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SectionTableManager is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            MemoryUtil.nmemFree(sectionInfoBasePtr);
            if (gridUploadScratchPtr != 0L) {
                MemoryUtil.nmemFree(gridUploadScratchPtr);
                gridUploadScratchPtr = 0L;
            }
        }
    }
}
