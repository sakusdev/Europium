package org.sakus.europium.pipeline.clipmap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoxelClipmapCacheTest {
    @Test
    void compressesRleDeflateEnforcesStrictLruCapAndRespectsDistantHorizonsAutoOff() throws Exception {
        byte[] sample = new byte[4096];
        for (int i = 0; i < 2048; i++) {
            sample[i] = 1;
        }
        byte[] compressed = VoxelClipmapCache.encodeRleDeflate(sample);
        assertTrue(compressed.length < sample.length / 4, "RLE+Deflate should compress sparse voxel columns");
        assertArrayEquals(sample, VoxelClipmapCache.decodeRleDeflate(compressed));

        // Strict LRU capacity eviction
        try (VoxelClipmapCache cache = new VoxelClipmapCache(compressed.length * 2L + 4L)) {
            assertTrue(cache.isEffectivelyEnabled());
            cache.putCompressedColumn(0, 0, 72, 60, 0xFF336699, sample);
            cache.putCompressedColumn(1, 0, 74, 60, 0xFF336699, sample);
            assertEquals(2, cache.cachedChunkCount());

            // Touch (0,0) so (1,0) becomes LRU
            cache.getColumn(0, 0);
            cache.putCompressedColumn(2, 0, 76, 60, 0xFF336699, sample);
            assertEquals(2, cache.cachedChunkCount());
            assertNull(cache.getColumn(1, 0), "Oldest LRU column should be evicted");
            assertTrue(cache.cachedBytes() <= compressed.length * 2L + 4L);

            cache.setDistantHorizonsLoaded(true);
            assertFalse(cache.isEffectivelyEnabled(), "Distant Horizons presence must auto-disable clipmaps");
        }
    }
}
