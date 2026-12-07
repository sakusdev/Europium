package org.sakus.europium.pipeline.material;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.layout.MaterialEntryLayout;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * M5 Material registry mapping material keys/IDs ({@code 0..65535}) to 48-byte {@link MaterialEntryLayout}
 * entries in off-heap memory, keeping {@code PackedAxisQuad} (12B) and {@code SubVoxelQuad} (32B) free of
 * provisional block-atlas UV coordinates (SPEC M5).
 */
public final class MaterialAtlasRegistry implements AutoCloseable {
    public static final int MAX_MATERIALS = 65_536;
    public static final int DEFAULT_CAPACITY = 4_096;
    public static final int DEFAULT_TINT_WHITE = 0xFFFF_FFFF;

    public static final int BUCKET_COUNT = 5;
    private static final byte CLASS_UNSET = 0;
    private static final byte CLASS_LEGACY_ATLAS = 6;

    private int capacity;
    private long basePtr;
    private long bufferBytes;
    private final Map<String, Integer> keyToId = new HashMap<>();

    private int[] dirtyIds;
    private boolean[] dirtyFlags;
    private byte[] materialBucketClass;
    private final int[] arrayBucketMaterialCounts = new int[BUCKET_COUNT];
    private int legacyAtlasMaterialCount;
    private int dirtyCount;
    private int nextAutoId;
    private boolean closed;

    private final ExplicitFlushRingBuffer.Allocation stagingAlloc = new ExplicitFlushRingBuffer.Allocation();

    public MaterialAtlasRegistry() {
        this(DEFAULT_CAPACITY);
    }

    public MaterialAtlasRegistry(int capacity) {
        if (capacity <= 0 || capacity > MAX_MATERIALS) {
            throw new IllegalArgumentException("capacity must be in [1, " + MAX_MATERIALS + "], got " + capacity);
        }
        this.capacity = capacity;
        this.bufferBytes = (long) capacity * MaterialEntryLayout.SIZE_BYTES;
        this.basePtr = MemoryUtil.nmemCalloc(capacity, MaterialEntryLayout.SIZE_BYTES);
        if (this.basePtr == 0L) {
            throw new OutOfMemoryError("Failed to allocate off-heap MaterialTableBuffer mirror");
        }
        this.dirtyIds = new int[capacity];
        this.dirtyFlags = new boolean[capacity];
        this.materialBucketClass = new byte[capacity];
    }

    /**
     * Registers or updates a provisional Phase 1 MVP block-atlas material by string key.
     *
     * @return assigned 16-bit material ID in {@code [0, capacity)}.
     */
    public int registerAtlasSprite(
        String key,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan,
        float alphaCutoff
    ) {
        return registerOrUpdate(
            key,
            0,
            0,
            1,
            0.0f,
            0,
            alphaCutoff,
            DEFAULT_TINT_WHITE,
            uMin,
            vMin,
            uSpan,
            vSpan
        );
    }

    /**
     * Registers or updates a full 48-byte {@code MaterialEntry} by string key.
     */
    public int registerOrUpdate(
        String key,
        int bucketId,
        int baseLayer,
        int frameCount,
        float frameTime,
        int pbrFlags,
        float alphaCutoff,
        int tintPacked,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan
    ) {
        ensureOpen();
        Objects.requireNonNull(key, "key");
        if (key.isBlank()) {
            throw new IllegalArgumentException("Material key must not be blank");
        }
        Integer existing = keyToId.get(key);
        int id;
        if (existing != null) {
            id = existing;
        } else {
            while (nextAutoId < capacity && keyToId.containsValue(nextAutoId)) {
                nextAutoId++;
            }
            if (nextAutoId >= capacity) {
                if (capacity >= MAX_MATERIALS) {
                    throw new IllegalStateException("MaterialAtlasRegistry exhausted capacity " + capacity);
                }
                growCapacity((int) Math.min((long) MAX_MATERIALS, (long) capacity * 2L));
                while (nextAutoId < capacity && keyToId.containsValue(nextAutoId)) {
                    nextAutoId++;
                }
                if (nextAutoId >= capacity) {
                    throw new IllegalStateException("MaterialAtlasRegistry exhausted capacity " + capacity);
                }
            }
            id = nextAutoId++;
            keyToId.put(key, id);
        }
        setMaterial(
            id,
            bucketId,
            baseLayer,
            frameCount,
            frameTime,
            pbrFlags,
            alphaCutoff,
            tintPacked,
            uMin,
            vMin,
            uSpan,
            vSpan
        );
        return id;
    }

    /**
     * Writes an explicit {@code materialId} entry directly into off-heap memory and marks it dirty.
     */
    public void setMaterial(
        int materialId,
        int bucketId,
        int baseLayer,
        int frameCount,
        float frameTime,
        int pbrFlags,
        float alphaCutoff,
        int tintPacked,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan
    ) {
        ensureOpen();
        validateId(materialId);
        long addr = entryAddr(materialId);
        MaterialEntryLayout.write(
            addr,
            bucketId,
            baseLayer,
            frameCount,
            frameTime,
            pbrFlags,
            alphaCutoff,
            tintPacked,
            uMin,
            vMin,
            uSpan,
            vSpan
        );
        updateMaterialBucketClass(materialId, bucketId, pbrFlags);
        markDirty(materialId);
    }

    private void updateMaterialBucketClass(int materialId, int bucketId, int pbrFlags) {
        byte prev = materialBucketClass[materialId];
        if (prev >= 1 && prev <= BUCKET_COUNT) {
            arrayBucketMaterialCounts[prev - 1]--;
        } else if (prev == CLASS_LEGACY_ATLAS) {
            legacyAtlasMaterialCount--;
        }
        boolean arrayBacked = ((pbrFlags & MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED) != 0)
            && bucketId >= 0 && bucketId < BUCKET_COUNT;
        byte next = arrayBacked ? (byte) (bucketId + 1) : CLASS_LEGACY_ATLAS;
        materialBucketClass[materialId] = next;
        if (arrayBacked) {
            arrayBucketMaterialCounts[bucketId]++;
        } else {
            legacyAtlasMaterialCount++;
        }
    }

    /**
     * Returns the sole active array bucket index ({@code 0..4}) when zero legacy-atlas materials
     * exist and all registered materials reside in a single bucket, or {@code -1} otherwise.
     */
    public int soleArrayBucketId() {
        if (legacyAtlasMaterialCount > 0) {
            return -1;
        }
        int sole = -1;
        for (int b = 0; b < BUCKET_COUNT; b++) {
            if (arrayBucketMaterialCounts[b] > 0) {
                if (sole >= 0) {
                    return -1;
                }
                sole = b;
            }
        }
        return sole;
    }

    public int legacyAtlasMaterialCount() {
        return legacyAtlasMaterialCount;
    }

    public int findMaterialId(String key) {
        ensureOpen();
        Integer id = keyToId.get(key);
        return id != null ? id : -1;
    }

    /**
     * Queues dirty 48-byte {@code MaterialEntry} rows into {@code staging} and {@code dma}
     * with zero heap allocations.
     *
     * @return number of dirty materials queued.
     */
    public int queueDirtyUploads(
        ExplicitFlushRingBuffer staging,
        StagingDmaTransfer dma,
        GlBuffer materialTableGpuBuffer
    ) {
        ensureOpen();
        Objects.requireNonNull(staging, "staging");
        Objects.requireNonNull(dma, "dma");
        Objects.requireNonNull(materialTableGpuBuffer, "materialTableGpuBuffer");

        int count = dirtyCount;
        if (count == 0) {
            return 0;
        }
        for (int i = 0; i < count; i++) {
            int materialId = dirtyIds[i];
            dirtyFlags[materialId] = false;
            long byteOffset = (long) materialId * MaterialEntryLayout.SIZE_BYTES;
            staging.allocate(MaterialEntryLayout.SIZE_BYTES, MaterialEntryLayout.ALIGNMENT, stagingAlloc);
            MemoryUtil.memCopy(
                basePtr + byteOffset,
                stagingAlloc.writePtr,
                MaterialEntryLayout.SIZE_BYTES
            );
            dma.queueCopy(stagingAlloc.bufferOffset, materialTableGpuBuffer, byteOffset, MaterialEntryLayout.SIZE_BYTES);
        }
        dirtyCount = 0;
        return count;
    }

    public float atlasUMin(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readAtlasUMin(entryAddr(materialId));
    }

    public float atlasVMin(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readAtlasVMin(entryAddr(materialId));
    }

    public float atlasUSpan(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readAtlasUSpan(entryAddr(materialId));
    }

    public float atlasVSpan(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readAtlasVSpan(entryAddr(materialId));
    }

    public float alphaCutoff(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readAlphaCutoff(entryAddr(materialId));
    }

    public int tintPacked(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readTintPacked(entryAddr(materialId));
    }

    public int bucketId(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readBucketId(entryAddr(materialId));
    }

    public int baseLayer(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readBaseLayer(entryAddr(materialId));
    }

    public int frameCount(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readFrameCount(entryAddr(materialId));
    }

    public float frameTime(int materialId) {
        ensureOpen();
        validateId(materialId);
        return MaterialEntryLayout.readFrameTime(entryAddr(materialId));
    }

    /**
     * Dynamically grows material table capacity up to {@link #MAX_MATERIALS}.
     */
    public void growCapacity(int newCapacity) {
        ensureOpen();
        if (newCapacity <= capacity || newCapacity > MAX_MATERIALS) {
            throw new IllegalArgumentException(
                "newCapacity must be in (" + capacity + ", " + MAX_MATERIALS + "], got " + newCapacity
            );
        }
        long oldBytes = bufferBytes;
        long newBytes = (long) newCapacity * MaterialEntryLayout.SIZE_BYTES;
        long newPtr = MemoryUtil.nmemRealloc(basePtr, newBytes);
        if (newPtr == 0L) {
            throw new OutOfMemoryError("Failed to grow MaterialTableBuffer mirror to " + newBytes + " bytes");
        }
        MemoryUtil.memSet(newPtr + oldBytes, 0, newBytes - oldBytes);
        this.basePtr = newPtr;
        this.bufferBytes = newBytes;
        this.capacity = newCapacity;
        this.dirtyIds = Arrays.copyOf(dirtyIds, newCapacity);
        this.dirtyFlags = Arrays.copyOf(dirtyFlags, newCapacity);
        this.materialBucketClass = Arrays.copyOf(materialBucketClass, newCapacity);
    }

    public int dirtyCount() {
        return dirtyCount;
    }

    public int capacity() {
        return capacity;
    }

    public long bufferBytes() {
        return bufferBytes;
    }

    private void markDirty(int materialId) {
        if (!dirtyFlags[materialId]) {
            dirtyFlags[materialId] = true;
            dirtyIds[dirtyCount++] = materialId;
        }
    }

    private long entryAddr(int materialId) {
        return basePtr + (long) materialId * MaterialEntryLayout.SIZE_BYTES;
    }

    private void validateId(int materialId) {
        if (materialId < 0 || materialId >= capacity) {
            throw new IndexOutOfBoundsException("materialId out of range [0, " + capacity + "): " + materialId);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("MaterialAtlasRegistry is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            MemoryUtil.nmemFree(basePtr);
            keyToId.clear();
        }
    }
}
