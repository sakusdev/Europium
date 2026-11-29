package com.irisoptimize.pipeline.material;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaterialAtlasRegistryTest {

    @Test
    void registersUpdatesAndTracksDirtyMaterialEntries() {
        try (MaterialAtlasRegistry registry = new MaterialAtlasRegistry(128)) {
            int stoneId = registry.registerAtlasSprite("minecraft:stone", 0.0f, 0.0f, 0.25f, 0.25f, 0.0f);
            int leavesId = registry.registerAtlasSprite("minecraft:oak_leaves", 0.25f, 0.5f, 0.25f, 0.25f, 0.5f);

            assertEquals(0, stoneId);
            assertEquals(1, leavesId);
            assertEquals(2, registry.dirtyCount());

            assertEquals(0.0f, registry.atlasUMin(stoneId), 1e-6f);
            assertEquals(0.25f, registry.atlasUSpan(stoneId), 1e-6f);
            assertEquals(0.0f, registry.alphaCutoff(stoneId), 1e-6f);
            assertEquals(MaterialAtlasRegistry.DEFAULT_TINT_WHITE, registry.tintPacked(stoneId));

            assertEquals(0.25f, registry.atlasUMin(leavesId), 1e-6f);
            assertEquals(0.5f, registry.atlasVMin(leavesId), 1e-6f);
            assertEquals(0.5f, registry.alphaCutoff(leavesId), 1e-6f);

            // Re-registering same key updates existing ID without allocating a new ID
            int updatedId = registry.registerOrUpdate(
                "minecraft:oak_leaves",
                2,
                14,
                4,
                2.0f,
                0x3,
                0.75f,
                0xFF22AA33,
                0.5f,
                0.5f,
                0.125f,
                0.125f
            );
            assertEquals(leavesId, updatedId);
            assertEquals(2, registry.dirtyCount());
            assertEquals(2, registry.bucketId(leavesId));
            assertEquals(14, registry.baseLayer(leavesId));
            assertEquals(4, registry.frameCount(leavesId));
            assertEquals(2.0f, registry.frameTime(leavesId), 1e-6f);
            assertEquals(0.75f, registry.alphaCutoff(leavesId), 1e-6f);
            assertEquals(0xFF22AA33, registry.tintPacked(leavesId));
            assertEquals(0.5f, registry.atlasUMin(leavesId), 1e-6f);
            assertEquals(0.125f, registry.atlasUSpan(leavesId), 1e-6f);
        }
    }
}
