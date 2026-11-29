package com.irisoptimize.bridge.meshing;

import com.irisoptimize.bridge.IrisOptimizeConstants;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.pipeline.material.MaterialAtlasRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe provisional block-atlas material mapper (SPEC M5).
 *
 * <p>Maps {@code (uMin, vMin, uSpan, vSpan, alphaCutoff, tintPacked)} to dense 16-bit
 * {@code materialID}s ({@code 0..65535}) without performing any OpenGL calls on worker threads
 * and keeping {@code PackedAxisQuad} (12B) and {@code SubVoxelQuad} (32B) strictly free of
 * atlas UV rectangles.
 *
 * <p>{@code tintPacked} uses ARGB/XRGB byte order matching {@code decodeMaterialTint} in
 * {@code common_structs.glsl} ({@code R=[23..16], G=[15..8], B=[7..0]}).
 */
public final class SpriteMaterialMapper {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConstants.MOD_NAME);
    public static final int DEFAULT_CAPACITY = MaterialAtlasRegistry.MAX_MATERIALS;
    public static final int MAX_CAPACITY = MaterialAtlasRegistry.MAX_MATERIALS;
    public static final int DEFAULT_TINT_WHITE = MaterialAtlasRegistry.DEFAULT_TINT_WHITE;

    private record MaterialKey(
        String spriteName,
        int uMinBits,
        int vMinBits,
        int uSpanBits,
        int vSpanBits,
        int alphaCutoffBits,
        int tintPacked
    ) {
        static MaterialKey of(
            String spriteName,
            float uMin,
            float vMin,
            float uSpan,
            float vSpan,
            float alphaCutoff,
            int tintPacked
        ) {
            return new MaterialKey(
                spriteName != null ? spriteName : "",
                Float.floatToRawIntBits(normalizeZero(uMin)),
                Float.floatToRawIntBits(normalizeZero(vMin)),
                Float.floatToRawIntBits(normalizeZero(uSpan)),
                Float.floatToRawIntBits(normalizeZero(vSpan)),
                Float.floatToRawIntBits(normalizeZero(alphaCutoff)),
                tintPacked
            );
        }

        private static float normalizeZero(float value) {
            return value == 0.0f ? 0.0f : value;
        }
    }

    public record Entry(
        int materialId,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan,
        float alphaCutoff,
        int tintPacked
    ) {
    }

    private final int capacity;
    private final ConcurrentHashMap<MaterialKey, Integer> keyToId = new ConcurrentHashMap<>();
    private final Entry[] entries;
    private final String[] spriteNames;
    private final AtomicInteger count = new AtomicInteger(0);
    private final AtomicLong epoch = new AtomicLong(1L);
    private final AtomicBoolean capacityExhaustedLogged = new AtomicBoolean(false);
    private final Object writeLock = new Object();

    public SpriteMaterialMapper() {
        this(DEFAULT_CAPACITY);
    }

    public SpriteMaterialMapper(int capacity) {
        if (capacity <= 0 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("capacity must be in [1, " + MAX_CAPACITY + "], got " + capacity);
        }
        this.capacity = capacity;
        this.entries = new Entry[capacity];
        this.spriteNames = new String[capacity];
    }

    /**
     * Thread-safely resolves or registers a 16-bit {@code materialID} for the given sprite UV rect,
     * alpha cutoff, and ARGB tint.
     *
     * @return assigned {@code materialID} in {@code [0, capacity)}.
     */
    public int getOrRegister(
        float uMin,
        float vMin,
        float uSpan,
        float vSpan,
        float alphaCutoff,
        int tintPacked
    ) {
        return getOrRegister(
            null,
            uMin,
            vMin,
            uSpan,
            vSpan,
            alphaCutoff,
            tintPacked,
            PackedAxisQuadLayout.TINT_NONE,
            false
        );
    }

    /**
     * Thread-safely resolves or registers a 16-bit {@code materialID}, recording {@code spriteName}
     * for render-thread {@code Texture2DArray} extraction (never touching GL on workers) and forcing
     * {@link #DEFAULT_TINT_WHITE} when {@code biome2dActive} handles grass/foliage tinting so greedy
     * meshing merges across biome borders.
     */
    public int getOrRegister(
        String spriteName,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan,
        float alphaCutoff,
        int tintPacked,
        int tintType,
        boolean biome2dActive
    ) {
        boolean useBiome2d = biome2dActive
            && (tintType == PackedAxisQuadLayout.TINT_GRASS || tintType == PackedAxisQuadLayout.TINT_FOLIAGE);
        int effectiveTint = useBiome2d ? DEFAULT_TINT_WHITE : tintPacked;
        MaterialKey key = MaterialKey.of(spriteName, uMin, vMin, uSpan, vSpan, alphaCutoff, effectiveTint);
        Integer existing = keyToId.get(key);
        if (existing != null) {
            return existing;
        }

        synchronized (writeLock) {
            existing = keyToId.get(key);
            if (existing != null) {
                return existing;
            }
            int id = count.get();
            if (id >= capacity) {
                if (capacityExhaustedLogged.compareAndSet(false, true)) {
                    LOGGER.warn(
                        "SpriteMaterialMapper reached capacity {}; falling back to untinted/default material",
                        capacity
                    );
                }
                if (effectiveTint != DEFAULT_TINT_WHITE) {
                    MaterialKey untintedKey = MaterialKey.of(
                        spriteName, uMin, vMin, uSpan, vSpan, alphaCutoff, DEFAULT_TINT_WHITE
                    );
                    Integer untintedId = keyToId.get(untintedKey);
                    if (untintedId != null) {
                        return untintedId;
                    }
                }
                return 0;
            }
            entries[id] = new Entry(id, uMin, vMin, uSpan, vSpan, alphaCutoff, effectiveTint);
            spriteNames[id] = spriteName;
            count.lazySet(id + 1);
            keyToId.put(key, id);
            return id;
        }
    }

    /**
     * Synchronizes newly registered entries starting at {@code alreadySyncedCount} into
     * {@link MaterialAtlasRegistry} on the render thread with zero heap allocations.
     *
     * @return new total synced count.
     */
    public int syncToRegistry(MaterialAtlasRegistry registry, int alreadySyncedCount) {
        Objects.requireNonNull(registry, "registry");
        int total = count.get();
        int limit = Math.min(total, registry.capacity());
        for (int id = Math.max(0, alreadySyncedCount); id < limit; id++) {
            Entry e = entries[id];
            if (e != null) {
                registry.setMaterial(
                    id,
                    0,
                    0,
                    1,
                    0.0f,
                    0,
                    e.alphaCutoff(),
                    e.tintPacked(),
                    e.uMin(),
                    e.vMin(),
                    e.uSpan(),
                    e.vSpan()
                );
            }
        }
        return limit;
    }

    /**
     * Converts Sodium's ABGR vertex color ({@code [A:8][B:8][G:8][R:8]}) into the ARGB byte order
     * expected by {@code decodeMaterialTint} in {@code common_structs.glsl} ({@code [A:8][R:8][G:8][B:8]}).
     */
    public static int abgrToArgbTint(int abgr) {
        int r = abgr & 0xFF;
        int g = (abgr >>> 8) & 0xFF;
        int b = (abgr >>> 16) & 0xFF;
        if (r == 0xFF && g == 0xFF && b == 0xFF) {
            return DEFAULT_TINT_WHITE;
        }
        return 0xFF00_0000 | (r << 16) | (g << 8) | b;
    }

    public Entry getEntry(int materialId) {
        if (materialId < 0 || materialId >= count.get()) {
            throw new IndexOutOfBoundsException("materialId out of range: " + materialId);
        }
        return entries[materialId];
    }

    public String spriteName(int materialId) {
        if (materialId < 0 || materialId >= count.get()) {
            throw new IndexOutOfBoundsException("materialId out of range: " + materialId);
        }
        return spriteNames[materialId];
    }

    public int count() {
        return count.get();
    }

    public int capacity() {
        return capacity;
    }

    public long epoch() {
        return epoch.get();
    }

    public void clear() {
        synchronized (writeLock) {
            int n = count.getAndSet(0);
            keyToId.clear();
            for (int i = 0; i < n; i++) {
                entries[i] = null;
                spriteNames[i] = null;
            }
            epoch.incrementAndGet();
        }
    }
}
