package com.irisoptimize.bridge.meshing;

import com.irisoptimize.pipeline.material.MaterialAtlasRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class SpriteMaterialMapperTest {

    @Test
    void registersDeduplicatesAndSyncsToMaterialAtlasRegistry() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(256);

        int stoneId = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
        int duplicateStoneId = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
        int leavesId = mapper.getOrRegister(0.25f, 0.5f, 0.125f, 0.125f, 0.5f, 0xFF44AA22);

        assertEquals(0, stoneId);
        assertEquals(stoneId, duplicateStoneId);
        assertEquals(1, leavesId);
        assertEquals(2, mapper.count());

        // Different tint or alphaCutoff gets a distinct materialID
        int tintedStoneId = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, 0xFF112233);
        assertEquals(2, tintedStoneId);
        assertEquals(3, mapper.count());

        try (MaterialAtlasRegistry registry = new MaterialAtlasRegistry(256)) {
            int synced = mapper.syncToRegistry(registry, 0);
            assertEquals(3, synced);
            assertEquals(3, registry.dirtyCount());

            assertEquals(0.0f, registry.atlasUMin(stoneId), 1e-6f);
            assertEquals(0.25f, registry.atlasUSpan(stoneId), 1e-6f);
            assertEquals(0.0f, registry.alphaCutoff(stoneId), 1e-6f);
            assertEquals(SpriteMaterialMapper.DEFAULT_TINT_WHITE, registry.tintPacked(stoneId));

            assertEquals(0.25f, registry.atlasUMin(leavesId), 1e-6f);
            assertEquals(0.5f, registry.atlasVMin(leavesId), 1e-6f);
            assertEquals(0.125f, registry.atlasUSpan(leavesId), 1e-6f);
            assertEquals(0.5f, registry.alphaCutoff(leavesId), 1e-6f);
            assertEquals(0xFF44AA22, registry.tintPacked(leavesId));

            // Incremental sync only updates newly added materials
            int cutoutId = mapper.getOrRegister(0.5f, 0.0f, 0.25f, 0.25f, 0.1f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
            assertEquals(3, cutoutId);
            int syncedAfter = mapper.syncToRegistry(registry, synced);
            assertEquals(4, syncedAfter);
            assertEquals(4, registry.dirtyCount());
            assertEquals(0.1f, registry.alphaCutoff(cutoutId), 1e-6f);
        }
    }

    @Test
    void convertsSodiumAbgrVertexColorToGlslArgbTint() {
        // ABGR: A=0xFF, B=0x33, G=0xBB, R=0x11 -> ARGB: 0xFF11BB33
        assertEquals(0xFF11BB33, SpriteMaterialMapper.abgrToArgbTint(0xFF33BB11));
        assertEquals(SpriteMaterialMapper.DEFAULT_TINT_WHITE, SpriteMaterialMapper.abgrToArgbTint(0xFFFFFFFF));
    }

    @Test
    void concurrentRegistrationIsThreadSafeAndDeduplicates() throws Exception {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(1024);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int t = 0; t < 16; t++) {
                tasks.add(() -> mapper.getOrRegister(0.125f, 0.25f, 0.0625f, 0.0625f, 0.5f, 0xFF88CC44));
            }
            List<Future<Integer>> futures = pool.invokeAll(tasks);
            int expected = futures.get(0).get();
            for (Future<Integer> f : futures) {
                assertEquals(expected, f.get());
            }
            assertEquals(1, mapper.count());
        } finally {
            pool.shutdownNow();
        }
    }
}
