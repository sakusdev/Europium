package org.sakus.europium.bridge.meshing;

import org.sakus.europium.pipeline.material.MaterialAtlasRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test
    void spriteIdentityCacheResolvesNameOnceHitsFourSlotLruAndInvalidatesOnMapperClear() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(256);
        long initialEpoch = mapper.epoch();
        Object stoneSpriteToken = new Object();
        AtomicInteger nameResolveCalls = new AtomicInteger(0);

        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)) {
            int firstId = -1;
            for (int i = 0; i < 64; i++) {
                MeshingCaptureContext.CachedSpriteSlot slot = ctx.getOrCreateSpriteSlotForTest(
                    stoneSpriteToken,
                    () -> {
                        nameResolveCalls.incrementAndGet();
                        return "minecraft:block/stone";
                    },
                    0.0f, 0.0f, 0.25f, 0.25f
                );
                int id = ctx.resolveCachedMaterial(slot, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE, 0);
                if (i == 0) {
                    firstId = id;
                } else {
                    assertEquals(firstId, id);
                }
            }
            assertEquals(1, nameResolveCalls.get(), "Sprite name must be resolved at most once per sprite");
            assertEquals(1, ctx.spriteCacheSizeForTest());

            // Populate 4 inline LRU slots + 5th variant (evicts LRU, still never re-resolves sprite name)
            MeshingCaptureContext.CachedSpriteSlot slot = ctx.getOrCreateSpriteSlotForTest(
                stoneSpriteToken, () -> {
                    nameResolveCalls.incrementAndGet();
                    return "minecraft:block/stone";
                }, 0.0f, 0.0f, 0.25f, 0.25f
            );
            int t1 = ctx.resolveCachedMaterial(slot, 0.0f, 0xFF112233, 0);
            int t2 = ctx.resolveCachedMaterial(slot, 0.0f, 0xFF223344, 0);
            int t3 = ctx.resolveCachedMaterial(slot, 0.0f, 0xFF334455, 0);
            int t4 = ctx.resolveCachedMaterial(slot, 0.0f, 0xFF445566, 0);
            assertNotEquals(t1, t2);
            assertNotEquals(t3, t4);
            assertEquals(1, nameResolveCalls.get());

            // Clear increments mapper epoch and invalidates MeshingCaptureContext identity cache safely
            mapper.clear();
            assertEquals(initialEpoch + 1L, mapper.epoch());

            MeshingCaptureContext.CachedSpriteSlot postClearSlot = ctx.getOrCreateSpriteSlotForTest(
                stoneSpriteToken,
                () -> {
                    nameResolveCalls.incrementAndGet();
                    return "minecraft:block/stone";
                },
                0.0f, 0.0f, 0.25f, 0.25f
            );
            int postClearId = ctx.resolveCachedMaterial(postClearSlot, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE, 0);
            assertEquals(0, postClearId);
            assertEquals(2, nameResolveCalls.get(), "Epoch change after clear() must invalidate sprite identity cache");
        }
    }
}
