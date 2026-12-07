package org.sakus.europium.pipeline.layer3;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BerGeometryCacheTest {
    @Test
    void nonWcSwarHashImmediateDirtyingAnd60FrameRoundRobinWorkCleanly() {
        BerGeometryCache cache = new BerGeometryCache();
        assertTrue(cache.isEligibleForPromotion("minecraft:chest"));
        assertFalse(cache.isEligibleForPromotion("minecraft:beacon"));

        long scratch = MemoryUtil.nmemCalloc(1L, 256L);
        try {
            for (int i = 0; i < 64; i++) {
                MemoryUtil.memPutInt(scratch + i * 4L, i * 17);
            }
            long h1 = BerGeometryCache.computeNonWcSwarHash64(scratch, 256);
            MemoryUtil.memPutInt(scratch + 128L, 999999);
            long h2 = BerGeometryCache.computeNonWcSwarHash64(scratch, 256);
            assertNotEquals(h1, h2);

            // Initial insert -> cache miss (rebuild)
            assertFalse(cache.recordOrCheckCache(101L, scratch, 256, 0L));
            // Same hash next frame -> cache hit
            assertTrue(cache.recordOrCheckCache(101L, scratch, 256, 1L));
            // Immediate dirty event -> cache miss
            cache.invalidateImmediate(101L);
            assertFalse(cache.recordOrCheckCache(101L, scratch, 256, 2L));

            // 60-frame round-robin re-validation marks entries stale after >= 60 frames
            assertEquals(0, cache.stepRoundRobinRevalidation(30L));
            assertEquals(1, cache.stepRoundRobinRevalidation(62L));
            assertFalse(cache.recordOrCheckCache(101L, scratch, 256, 62L));
        } finally {
            MemoryUtil.nmemFree(scratch);
        }
    }
}
