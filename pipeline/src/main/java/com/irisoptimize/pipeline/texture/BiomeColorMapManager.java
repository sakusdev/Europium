package com.irisoptimize.pipeline.texture;

import com.irisoptimize.coregl.dsa.GlTexture2DArray;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;

/**
 * Pure Java 21 + LWJGL 2D Biome Color Map manager (SPEC §4.3 + Phase 2D).
 *
 * <p>Maintains a 2-layer {@link GlTexture2DArray} ({@code layer 0 = grass}, {@code layer 1 = foliage})
 * of size {@code gridBlocksXZ x gridBlocksXZ} ({@code GL_RGBA8}, {@code GL_LINEAR}, {@code GL_REPEAT}),
 * mapping chunk {@code (chunkX, chunkZ)} into {@code 16x16} tiles at
 * {@code ((chunkX & chunkMask) * 16, (chunkZ & chunkMask) * 16)} with zero per-frame heap allocations.
 */
public final class BiomeColorMapManager implements AutoCloseable {
    public static final int LAYER_GRASS = 0;
    public static final int LAYER_FOLIAGE = 1;
    public static final int LAYER_COUNT = 2;
    public static final int DEFAULT_GRID_BLOCKS_XZ = 1024;
    private static final int CHUNK_PIXELS = 16 * 16;
    private static final int LAYER_TILE_BYTES = CHUNK_PIXELS * 4;
    private static final int SLOT_STAGING_BYTES = LAYER_TILE_BYTES * LAYER_COUNT;

    private final int gridBlocksXZ;
    private final int chunkGridSize;
    private final int chunkMask;
    private final int totalSlots;

    private final GlTexture2DArray biomeTexture;
    private final long stagingMirrorPtr;
    private final boolean[] slotDirty;
    private final int[] dirtySlots;
    private int dirtyCount;
    private boolean enabled;
    private boolean closed;

    public BiomeColorMapManager() {
        this(DEFAULT_GRID_BLOCKS_XZ);
    }

    public BiomeColorMapManager(int gridBlocksXZ) {
        if (gridBlocksXZ < 16 || (gridBlocksXZ & (gridBlocksXZ - 1)) != 0) {
            throw new IllegalArgumentException(
                "gridBlocksXZ must be a power of two >= 16, got " + gridBlocksXZ
            );
        }
        this.gridBlocksXZ = gridBlocksXZ;
        this.chunkGridSize = gridBlocksXZ >>> 4;
        this.chunkMask = chunkGridSize - 1;
        this.totalSlots = chunkGridSize * chunkGridSize;

        this.biomeTexture = new GlTexture2DArray();
        this.biomeTexture.allocateImmutable(1, GL11C.GL_RGBA8, gridBlocksXZ, gridBlocksXZ, LAYER_COUNT);
        this.biomeTexture.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
        this.biomeTexture.setWrap(GL11C.GL_REPEAT, GL11C.GL_REPEAT);

        this.stagingMirrorPtr = MemoryUtil.nmemCalloc(totalSlots, SLOT_STAGING_BYTES);
        if (this.stagingMirrorPtr == 0L) {
            this.biomeTexture.close();
            throw new OutOfMemoryError("Failed to allocate BiomeColorMapManager staging mirror");
        }
        this.slotDirty = new boolean[totalSlots];
        this.dirtySlots = new int[totalSlots];

        clearToWhite();
    }

    /**
     * Resets all texels in both grass and foliage layers to opaque white ({@code 0xFFFFFFFF})
     * and clears pending dirty chunk uploads.
     */
    public void clearToWhite() {
        ensureOpen();
        MemoryUtil.memSet(stagingMirrorPtr, 0xFF, (long) totalSlots * SLOT_STAGING_BYTES);
        long whiteTilePtr = MemoryUtil.nmemAlloc((long) gridBlocksXZ * gridBlocksXZ * 4L);
        try {
            MemoryUtil.memSet(whiteTilePtr, 0xFF, (long) gridBlocksXZ * gridBlocksXZ * 4L);
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                biomeTexture.uploadLayerSubImage(
                    0, 0, 0, layer, gridBlocksXZ, gridBlocksXZ, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, whiteTilePtr
                );
            }
        } finally {
            MemoryUtil.nmemFree(whiteTilePtr);
        }
        Arrays.fill(slotDirty, false);
        dirtyCount = 0;
        enabled = false;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int gridBlocksXZ() {
        return gridBlocksXZ;
    }

    public int chunkGridSize() {
        return chunkGridSize;
    }

    public int chunkMask() {
        return chunkMask;
    }

    public int textureId() {
        return biomeTexture.id();
    }

    public GlTexture2DArray texture() {
        return biomeTexture;
    }

    public int dirtyChunkCount() {
        return dirtyCount;
    }

    public int tileOriginX(int chunkX) {
        return (chunkX & chunkMask) << 4;
    }

    public int tileOriginZ(int chunkZ) {
        return (chunkZ & chunkMask) << 4;
    }

    public int slotIndex(int chunkX, int chunkZ) {
        return ((chunkZ & chunkMask) * chunkGridSize) | (chunkX & chunkMask);
    }

    /**
     * Queues a {@code 16x16} chunk's grass and foliage colors (packed as {@code ARGB} or {@code XRGB},
     * 256 ints indexed as {@code (lz << 4) | lx}) into the zero-allocation dirty queue.
     */
    public void queueChunkColorsArgb(int chunkX, int chunkZ, int[] grassArgb256, int[] foliageArgb256) {
        ensureOpen();
        if (grassArgb256 == null || grassArgb256.length < CHUNK_PIXELS) {
            throw new IllegalArgumentException("grassArgb256 must have length >= 256");
        }
        if (foliageArgb256 == null || foliageArgb256.length < CHUNK_PIXELS) {
            throw new IllegalArgumentException("foliageArgb256 must have length >= 256");
        }

        int slot = slotIndex(chunkX, chunkZ);
        long slotPtr = stagingMirrorPtr + (long) slot * SLOT_STAGING_BYTES;
        long grassPtr = slotPtr;
        long foliagePtr = slotPtr + LAYER_TILE_BYTES;

        for (int i = 0; i < CHUNK_PIXELS; i++) {
            MemoryUtil.memPutInt(grassPtr + (long) i * 4L, argbToRgbaLe(grassArgb256[i]));
            MemoryUtil.memPutInt(foliagePtr + (long) i * 4L, argbToRgbaLe(foliageArgb256[i]));
        }

        markSlotDirty(slot);
        enabled = true;
    }

    /**
     * Queues a {@code 16x16} chunk's raw {@code RGBA8} bytes ({@code 1024} bytes each) into the
     * zero-allocation dirty queue.
     */
    public void queueChunkColorsRgba(int chunkX, int chunkZ, long grassRgbaPtr, long foliageRgbaPtr) {
        ensureOpen();
        if (grassRgbaPtr == 0L || foliageRgbaPtr == 0L) {
            throw new IllegalArgumentException("grassRgbaPtr and foliageRgbaPtr must be non-null");
        }
        int slot = slotIndex(chunkX, chunkZ);
        long slotPtr = stagingMirrorPtr + (long) slot * SLOT_STAGING_BYTES;
        MemoryUtil.memCopy(grassRgbaPtr, slotPtr, LAYER_TILE_BYTES);
        MemoryUtil.memCopy(foliageRgbaPtr, slotPtr + LAYER_TILE_BYTES, LAYER_TILE_BYTES);
        markSlotDirty(slot);
        enabled = true;
    }

    /**
     * Flushes all queued dirty {@code 16x16} chunk tiles into {@link #biomeTexture} via DSA
     * {@code glTextureSubImage3D}. Designed for Pass 1 Frame Prologue with zero heap allocations.
     *
     * @return number of chunk tiles uploaded.
     */
    public int flushDirtyUploads() {
        ensureOpen();
        int count = dirtyCount;
        if (count == 0) {
            return 0;
        }
        for (int i = 0; i < count; i++) {
            int slot = dirtySlots[i];
            slotDirty[slot] = false;
            int tileX = (slot & chunkMask) << 4;
            int tileZ = (slot / chunkGridSize) << 4;
            long slotPtr = stagingMirrorPtr + (long) slot * SLOT_STAGING_BYTES;
            biomeTexture.uploadLayerSubImage(
                0, tileX, tileZ, LAYER_GRASS, 16, 16, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, slotPtr
            );
            biomeTexture.uploadLayerSubImage(
                0, tileX, tileZ, LAYER_FOLIAGE, 16, 16, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, slotPtr + LAYER_TILE_BYTES
            );
        }
        dirtyCount = 0;
        return count;
    }

    private void markSlotDirty(int slot) {
        if (!slotDirty[slot]) {
            slotDirty[slot] = true;
            dirtySlots[dirtyCount++] = slot;
        }
    }

    /**
     * Converts {@code 0xAARRGGBB} (Java ARGB) into little-endian {@code 0xAABBGGRR} so
     * {@code memPutInt} writes {@code [R, G, B, A]} bytes for {@code GL_RGBA / GL_UNSIGNED_BYTE}.
     */
    public static int argbToRgbaLe(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return 0xFF00_0000 | (b << 16) | (g << 8) | r;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("BiomeColorMapManager is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            biomeTexture.close();
            MemoryUtil.nmemFree(stagingMirrorPtr);
        }
    }
}
