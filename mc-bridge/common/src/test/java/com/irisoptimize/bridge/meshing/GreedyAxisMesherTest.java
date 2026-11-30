package com.irisoptimize.bridge.meshing;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.coregl.layout.ClusterMetaLayout;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.*;

class GreedyAxisMesherTest {

    @Test
    void compressesFull16x16FacesAcrossAllSixDirectionsWithBitExactCornerMatch() {
        GreedyAxisMesher mesher = new GreedyAxisMesher();
        GreedyAxisMesher.MergeResult result = new GreedyAxisMesher.MergeResult();
        int matId = 42;
        int sectionId = 123;
        int subFlags = PackedAxisQuadLayout.packQuadLightSubFlags(15, 7);
        int flags = PackedAxisQuadLayout.packFlags(false, PackedAxisQuadLayout.UV_ORIENT_FLIP_V, false);

        long srcPtr = MemoryUtil.nmemAlloc(256L * PackedAxisQuadLayout.SIZE_BYTES);
        long dstPtr = MemoryUtil.nmemAlloc(256L * PackedAxisQuadLayout.SIZE_BYTES);
        try {
            for (int faceDir = 0; faceDir < 6; faceDir++) {
                int slice = 5;
                float expectedMinX = Float.POSITIVE_INFINITY;
                float expectedMinY = Float.POSITIVE_INFINITY;
                float expectedMinZ = Float.POSITIVE_INFINITY;
                float expectedMaxX = Float.NEGATIVE_INFINITY;
                float expectedMaxY = Float.NEGATIVE_INFINITY;
                float expectedMaxZ = Float.NEGATIVE_INFINITY;

                int idx = 0;
                for (int v = 0; v < 16; v++) {
                    for (int u = 0; u < 16; u++) {
                        int bx;
                        int by;
                        int bz;
                        if (faceDir <= 1) {
                            bx = u;
                            by = slice;
                            bz = v;
                        } else if (faceDir <= 3) {
                            bx = u;
                            by = v;
                            bz = slice;
                        } else {
                            bx = slice;
                            by = v;
                            bz = u;
                        }
                        PackedAxisQuadLayout.write(
                            srcPtr + (long) idx * PackedAxisQuadLayout.SIZE_BYTES,
                            bx, by, bz, 1, 1, faceDir, false, flags, matId, 0, sectionId, subFlags
                        );
                        idx++;

                        float[] bounds = decodeQuadBounds(bx, by, bz, 1, 1, faceDir);
                        expectedMinX = Math.min(expectedMinX, bounds[0]);
                        expectedMinY = Math.min(expectedMinY, bounds[1]);
                        expectedMinZ = Math.min(expectedMinZ, bounds[2]);
                        expectedMaxX = Math.max(expectedMaxX, bounds[3]);
                        expectedMaxY = Math.max(expectedMaxY, bounds[4]);
                        expectedMaxZ = Math.max(expectedMaxZ, bounds[5]);
                    }
                }

                int outCount = mesher.mergeAndBucket(srcPtr, 256, dstPtr, result);
                assertEquals(1, outCount, "Expected 256 identical quads to merge to 1 for faceDir=" + faceDir);
                for (int d = 0; d < 6; d++) {
                    assertEquals(d == faceDir ? 1 : 0, result.dirCounts[d]);
                }

                int posAndSize = PackedAxisQuadLayout.readPosAndSize(dstPtr);
                int materialAndUv = PackedAxisQuadLayout.readMaterialAndUv(dstPtr);
                int sectionAndMeta = PackedAxisQuadLayout.readSectionAndMeta(dstPtr);

                int outX = PackedAxisQuadLayout.unpackX(posAndSize);
                int outY = PackedAxisQuadLayout.unpackY(posAndSize);
                int outZ = PackedAxisQuadLayout.unpackZ(posAndSize);
                int outW = PackedAxisQuadLayout.unpackWidth(posAndSize);
                int outH = PackedAxisQuadLayout.unpackHeight(posAndSize);
                int outFace = PackedAxisQuadLayout.unpackFaceDir(posAndSize);

                assertEquals(16, outW);
                assertEquals(16, outH);
                assertEquals(faceDir, outFace);
                assertEquals(flags, PackedAxisQuadLayout.unpackFlags(posAndSize));
                assertEquals(matId, PackedAxisQuadLayout.unpackMaterialId(materialAndUv));
                assertEquals(sectionId, PackedAxisQuadLayout.unpackChunkSectionId(sectionAndMeta));
                assertEquals(subFlags, PackedAxisQuadLayout.unpackSubFlags(sectionAndMeta));

                float[] mergedBounds = decodeQuadBounds(outX, outY, outZ, outW, outH, outFace);
                assertEquals(Float.floatToRawIntBits(expectedMinX), Float.floatToRawIntBits(mergedBounds[0]));
                assertEquals(Float.floatToRawIntBits(expectedMinY), Float.floatToRawIntBits(mergedBounds[1]));
                assertEquals(Float.floatToRawIntBits(expectedMinZ), Float.floatToRawIntBits(mergedBounds[2]));
                assertEquals(Float.floatToRawIntBits(expectedMaxX), Float.floatToRawIntBits(mergedBounds[3]));
                assertEquals(Float.floatToRawIntBits(expectedMaxY), Float.floatToRawIntBits(mergedBounds[4]));
                assertEquals(Float.floatToRawIntBits(expectedMaxZ), Float.floatToRawIntBits(mergedBounds[5]));

                assertEquals(expectedMinX, result.dirMinX[faceDir]);
                assertEquals(expectedMinY, result.dirMinY[faceDir]);
                assertEquals(expectedMinZ, result.dirMinZ[faceDir]);
                assertEquals(expectedMaxX, result.dirMaxX[faceDir]);
                assertEquals(expectedMaxY, result.dirMaxY[faceDir]);
                assertEquals(expectedMaxZ, result.dirMaxZ[faceDir]);
            }
        } finally {
            MemoryUtil.nmemFree(srcPtr);
            MemoryUtil.nmemFree(dstPtr);
        }
    }

    @Test
    void neverMergesAcrossMaterialsUvOrientLightCutoutLeafOrBoundsAndBypassesLargeQuads() {
        GreedyAxisMesher mesher = new GreedyAxisMesher();
        GreedyAxisMesher.MergeResult result = new GreedyAxisMesher.MergeResult();
        long srcPtr = MemoryUtil.nmemAlloc(512L * PackedAxisQuadLayout.SIZE_BYTES);
        long dstPtr = MemoryUtil.nmemAlloc(512L * PackedAxisQuadLayout.SIZE_BYTES);
        try {
            // 1. Checkerboard materials -> 0 merges (256 -> 256)
            int idx = 0;
            int lightA = PackedAxisQuadLayout.packQuadLightSubFlags(15, 0);
            int flagsOpaque = PackedAxisQuadLayout.packFlags(false, 0, false);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int mat = ((x + y) & 1) == 0 ? 1 : 2;
                    PackedAxisQuadLayout.write(
                        srcPtr + (long) idx++ * PackedAxisQuadLayout.SIZE_BYTES,
                        x, y, 3, 1, 1, SectionQuadClassifier.FACE_POS_Z, false, flagsOpaque, mat, 0, 1, lightA
                    );
                }
            }
            assertEquals(256, mesher.mergeAndBucket(srcPtr, 256, dstPtr, result));

            // 2. Differing uvOrient across adjacent cells -> never merge
            int flagsFlipU = PackedAxisQuadLayout.packFlags(false, PackedAxisQuadLayout.UV_ORIENT_FLIP_U, false);
            PackedAxisQuadLayout.write(srcPtr, 0, 0, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightA);
            PackedAxisQuadLayout.write(srcPtr + 12L, 1, 0, 0, 1, 1, 3, false, flagsFlipU, 10, 0, 1, lightA);
            assertEquals(2, mesher.mergeAndBucket(srcPtr, 2, dstPtr, result));

            // 3. Differing quad light (sky, block) -> never merge
            int lightB = PackedAxisQuadLayout.packQuadLightSubFlags(14, 0);
            int lightC = PackedAxisQuadLayout.packQuadLightSubFlags(15, 1);
            PackedAxisQuadLayout.write(srcPtr, 0, 0, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightA);
            PackedAxisQuadLayout.write(srcPtr + 12L, 1, 0, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightB);
            PackedAxisQuadLayout.write(srcPtr + 24L, 0, 1, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightC);
            assertEquals(3, mesher.mergeAndBucket(srcPtr, 3, dstPtr, result));

            // 4. Cutout vs opaque and leaf vs non-leaf -> never merge
            int flagsCutout = PackedAxisQuadLayout.packFlags(true, 0, false);
            int flagsLeaf = PackedAxisQuadLayout.packFlags(true, 0, true);
            PackedAxisQuadLayout.write(srcPtr, 0, 0, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightA);
            PackedAxisQuadLayout.write(srcPtr + 12L, 1, 0, 0, 1, 1, 3, false, flagsCutout, 10, 0, 1, lightA);
            PackedAxisQuadLayout.write(srcPtr + 24L, 2, 0, 0, 1, 1, 3, false, flagsLeaf, 10, 0, 1, lightA);
            assertEquals(3, mesher.mergeAndBucket(srcPtr, 3, dstPtr, result));

            // 5. Section boundary x=15 vs x=0 on next row y=1 -> never wraps or merges
            PackedAxisQuadLayout.write(srcPtr, 15, 0, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightA);
            PackedAxisQuadLayout.write(srcPtr + 12L, 0, 1, 0, 1, 1, 3, false, flagsOpaque, 10, 0, 1, lightA);
            assertEquals(2, mesher.mergeAndBucket(srcPtr, 2, dstPtr, result));

            // 6. w > 1 || h > 1 and out-of-range faceDir bypass cleanly without corruption
            PackedAxisQuadLayout.write(srcPtr, 2, 2, 2, 4, 2, 3, false, flagsOpaque, 10, 0, 1, lightA);
            PackedAxisQuadLayout.write(srcPtr + 12L, 0, 0, 0, 1, 1, 7, false, flagsOpaque, 10, 0, 1, lightA);
            assertEquals(2, mesher.mergeAndBucket(srcPtr, 2, dstPtr, result));
            assertEquals(1, result.dirCounts[3]);
            assertEquals(1, result.extraBypassCount);
            int bypassPos = PackedAxisQuadLayout.readPosAndSize(dstPtr);
            assertEquals(4, PackedAxisQuadLayout.unpackWidth(bypassPos));
            assertEquals(2, PackedAxisQuadLayout.unpackHeight(bypassPos));
            assertEquals(7, PackedAxisQuadLayout.unpackFaceDir(PackedAxisQuadLayout.readPosAndSize(dstPtr + 12L)));
        } finally {
            MemoryUtil.nmemFree(srcPtr);
            MemoryUtil.nmemFree(dstPtr);
        }
    }

    @Test
    void zeroHeapAllocationsAfterWarmupAndSafeVectorApiProbeAndPayloadIntegration() {
        // Optional Vector API probe must never throw or require --add-modules
        assertDoesNotThrow(GreedyAxisMesher::isVectorApiAvailable);

        GreedyAxisMesher mesher = new GreedyAxisMesher();
        GreedyAxisMesher.MergeResult result = new GreedyAxisMesher.MergeResult();
        int flagsOpaque = PackedAxisQuadLayout.packFlags(false, 0, false);
        int light = PackedAxisQuadLayout.packQuadLightSubFlags(15, 0);

        long srcPtr = MemoryUtil.nmemAlloc(256L * PackedAxisQuadLayout.SIZE_BYTES);
        long dstPtr = MemoryUtil.nmemAlloc(256L * PackedAxisQuadLayout.SIZE_BYTES);
        try {
            int idx = 0;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    PackedAxisQuadLayout.write(
                        srcPtr + (long) idx++ * PackedAxisQuadLayout.SIZE_BYTES,
                        x, y, 4, 1, 1, 3, false, flagsOpaque, 5, 0, 1, light
                    );
                }
            }

            for (int w = 0; w < 64; w++) {
                assertEquals(1, mesher.mergeAndBucket(srcPtr, 256, dstPtr, result));
            }

            var bean = ManagementFactory.getThreadMXBean();
            if (bean instanceof com.sun.management.ThreadMXBean sunBean && sunBean.isThreadAllocatedMemorySupported()) {
                sunBean.setThreadAllocatedMemoryEnabled(true);
                long before = sunBean.getCurrentThreadAllocatedBytes();
                for (int i = 0; i < 100; i++) {
                    int out = mesher.mergeAndBucket(srcPtr, 256, dstPtr, result);
                    if (out != 1) {
                        fail("Unexpected merge count: " + out);
                    }
                }
                long after = sunBean.getCurrentThreadAllocatedBytes();
                assertEquals(0L, after - before, "GreedyAxisMesher allocated heap bytes after warmup");
            }
        } finally {
            MemoryUtil.nmemFree(srcPtr);
            MemoryUtil.nmemFree(dstPtr);
        }

        // Verify MeshingCaptureContext + SectionMeshPayload integration for leaf vs non-leaf & raw/greedy stats
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
        int matStone = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
        int matLeaf = mapper.getOrRegister(0.25f, 0.0f, 0.25f, 0.25f, 0.5f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)) {
            ctx.beginSection(1, 4, 2);
            for (int y = 0; y < 4; y++) {
                for (int x = 0; x < 4; x++) {
                    SectionQuadClassifier.classifyAndEmit(
                        x, y, 1.0f, 0.0f, 0.0f,
                        x + 1.0f, y, 1.0f, 1.0f, 0.0f,
                        x + 1.0f, y + 1.0f, 1.0f, 1.0f, 1.0f,
                        x, y + 1.0f, 1.0f, 0.0f, 1.0f,
                        matStone, 0, 0, false, false, false, false, 15, 0, true, false, ctx
                    );
                }
            }
            SectionQuadClassifier.classifyAndEmit(
                5.0f, 0.0f, 3.0f, 0.0f, 0.0f,
                6.0f, 0.0f, 3.0f, 1.0f, 0.0f,
                6.0f, 1.0f, 3.0f, 1.0f, 1.0f,
                5.0f, 1.0f, 3.0f, 0.0f, 1.0f,
                matLeaf, 0, 0, true, false, false, false, 15, 0, true, true, ctx
            );
            try (SectionMeshPayload payload = ctx.buildPayloadAndReset()) {
                assertNotNull(payload);
                assertEquals(17, payload.rawAxisQuadCount());
                assertEquals(2, payload.greedyAxisQuadCount());
                assertEquals(1, payload.axisOpaqueCount());
                assertEquals(1, payload.axisCutoutCount());
                assertEquals(1, payload.axisLeafCutoutCount());
                assertTrue(payload.hasDirectionalAxisBuckets());
                assertEquals(1, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE + 3));
                assertEquals(1, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_LEAF_CUTOUT_BASE + 3));
            }
        }

        // Verify IrisOptimizeBootstrap Phase 2B / Step 2 property parsers & defaults
        assertEquals(16.0f, IrisOptimizeBootstrap.parseLeafSolidifyDistance(null, null));
        assertEquals(32.5f, IrisOptimizeBootstrap.parseLeafSolidifyDistance("32.5", "12.0"));
        assertEquals(16.0f, IrisOptimizeBootstrap.parseLeafSolidifyDistance("", "16.0"));
        assertFalse(IrisOptimizeBootstrap.isStochasticAlphaEnabled("false", null));
        assertTrue(IrisOptimizeBootstrap.isStochasticAlphaEnabled("true", null));
        assertTrue(IrisOptimizeBootstrap.isStochasticAlphaEnabled(null, "1"));
    }

    @Test
    void mergesCrossBiomeGrassQuadsWithTintType1WhenBiome2dActive() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
        // Simulate Plains grass vs Desert grass vertex tint on the same sprite with Biome2D active:
        // SpriteMaterialMapper must force DEFAULT_TINT_WHITE so both biomes share one materialID.
        int matPlainsGrass = mapper.getOrRegister(
            "minecraft:block/grass_block_top",
            0.0f, 0.0f, 0.0625f, 0.0625f, 0.0f,
            0xFF55BB44,
            PackedAxisQuadLayout.TINT_GRASS,
            true
        );
        int matDesertGrass = mapper.getOrRegister(
            "minecraft:block/grass_block_top",
            0.0f, 0.0f, 0.0625f, 0.0625f, 0.0f,
            0xFFAA9933,
            PackedAxisQuadLayout.TINT_GRASS,
            true
        );
        assertEquals(matPlainsGrass, matDesertGrass);
        assertEquals(SpriteMaterialMapper.DEFAULT_TINT_WHITE, mapper.getEntry(matPlainsGrass).tintPacked());

        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)) {
            ctx.beginSection(0, 4, 0);
            // Emit 16x16 top-face grass quads spanning two biomes (x=0..7 Plains, x=8..15 Desert)
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int mat = x < 8 ? matPlainsGrass : matDesertGrass;
                    SectionQuadClassifier.classifyAndEmit(
                        x, 5.0f, z, 0.0f, 0.0f,
                        x, 5.0f, z + 1.0f, 0.0f, 1.0f,
                        x + 1.0f, 5.0f, z + 1.0f, 1.0f, 1.0f,
                        x + 1.0f, 5.0f, z, 1.0f, 0.0f,
                        mat, 0, PackedAxisQuadLayout.TINT_GRASS,
                        false, false, false, false, 15, 0, true, false, ctx
                    );
                }
            }
            try (SectionMeshPayload payload = ctx.buildPayloadAndReset()) {
                assertNotNull(payload);
                assertEquals(256, payload.rawAxisQuadCount());
                assertEquals(1, payload.greedyAxisQuadCount(),
                    "256 cross-biome grass quads must greedy-merge into 1 Layer 1a PackedAxisQuad");
                assertEquals(1, payload.axisOpaqueCount());
                int posAndSize = PackedAxisQuadLayout.readPosAndSize(payload.axisOpaquePtr());
                assertEquals(16, PackedAxisQuadLayout.unpackWidth(posAndSize));
                assertEquals(16, PackedAxisQuadLayout.unpackHeight(posAndSize));
                assertEquals(PackedAxisQuadLayout.TINT_GRASS, PackedAxisQuadLayout.unpackTintType(posAndSize));
            }
        }
    }

    @Test
    void mergesMultipleTinyDirectionalBucketsWhilePreservingLargeAndSoloDirectionalBuckets() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
        int matStone = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
        int matCutout = mapper.getOrRegister(0.25f, 0.0f, 0.25f, 0.25f, 0.5f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);

        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)) {
            ctx.beginSection(2, 4, -1);

            // 20 distinct non-mergeable opaque +Y quads (dir 1 >= 16 -> MUST keep explicit faceDir 1)
            for (int i = 0; i < 20; i++) {
                int x = (i * 2) & 15;
                int z = (i >> 3) * 2;
                int mat = mapper.getOrRegister(
                    "stone_" + i, (i & 3) * 0.1f, 0.0f, 0.1f, 0.1f, 0.0f,
                    SpriteMaterialMapper.DEFAULT_TINT_WHITE, PackedAxisQuadLayout.TINT_NONE, true
                );
                SectionQuadClassifier.classifyAndEmit(
                    x, 5.0f, z, 0.0f, 0.0f,
                    x, 5.0f, z + 1.0f, 0.0f, 1.0f,
                    x + 1.0f, 5.0f, z + 1.0f, 1.0f, 1.0f,
                    x + 1.0f, 5.0f, z, 1.0f, 0.0f,
                    mat, 0, 0, false, false, false, false, 15, 0, true, false, ctx
                );
            }

            // Tiny opaque buckets across 3 directions: -Y (dir 0: 2 quads), -Z (dir 2: 3 quads), -X (dir 4: 1 quad)
            for (int i = 0; i < 2; i++) {
                SectionQuadClassifier.classifyAndEmit(
                    i * 3.0f, 2.0f, 1.0f, 0f, 0f,
                    i * 3.0f + 1.0f, 2.0f, 1.0f, 1f, 0f,
                    i * 3.0f + 1.0f, 2.0f, 2.0f, 1f, 1f,
                    i * 3.0f, 2.0f, 2.0f, 0f, 1f,
                    matStone, 0, 0, false, false, false, false, 15, 0, true, false, ctx
                );
            }
            for (int i = 0; i < 3; i++) {
                SectionQuadClassifier.classifyAndEmit(
                    i * 2.0f + 1.0f, 3.0f, 8.0f, 0f, 0f,
                    i * 2.0f + 1.0f, 4.0f, 8.0f, 0f, 1f,
                    i * 2.0f, 4.0f, 8.0f, 1f, 1f,
                    i * 2.0f, 3.0f, 8.0f, 1f, 0f,
                    matStone, 0, 0, false, false, false, false, 15, 0, true, false, ctx
                );
            }
            SectionQuadClassifier.classifyAndEmit(
                10.0f, 6.0f, 3.0f, 0f, 0f,
                10.0f, 6.0f, 4.0f, 1f, 0f,
                10.0f, 7.0f, 4.0f, 1f, 1f,
                10.0f, 7.0f, 3.0f, 0f, 1f,
                matStone, 0, 0, false, false, false, false, 15, 0, true, false, ctx
            );

            // Solo tiny cutout bucket in +Z (dir 3: 4 quads) -> MUST NOT be merged when tinyBucketCount < 2
            for (int i = 0; i < 4; i++) {
                SectionQuadClassifier.classifyAndEmit(
                    i * 2.0f, 1.0f, 12.0f, 0f, 0f,
                    i * 2.0f + 1.0f, 1.0f, 12.0f, 1f, 0f,
                    i * 2.0f + 1.0f, 2.0f, 12.0f, 1f, 1f,
                    i * 2.0f, 2.0f, 12.0f, 0f, 1f,
                    matCutout, 0, 0, true, false, false, false, 15, 0, true, false, ctx
                );
            }

            try (SectionMeshPayload payload = ctx.buildPayloadAndReset()) {
                assertNotNull(payload);
                assertEquals(26, payload.axisOpaqueCount());
                assertEquals(4, payload.axisCutoutCount());

                // Opaque: dir 1 kept as 20 directional quads; dirs 0, 2, 4 merged into trailing tiny slot 6 (6 quads)
                assertEquals(20, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE + 1));
                assertEquals(0, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE + 0));
                assertEquals(0, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE + 2));
                assertEquals(0, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE + 4));
                int tinyIdx = SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE + SectionMeshPayload.AXIS_BUCKET_TINY_OFFSET;
                assertEquals(6, payload.axisBucketCount(tinyIdx));
                assertEquals(0.0f, payload.axisBucketMinX(tinyIdx));
                assertEquals(2.0f, payload.axisBucketMinY(tinyIdx));
                assertEquals(1.0f, payload.axisBucketMinZ(tinyIdx));
                assertEquals(10.0f, payload.axisBucketMaxX(tinyIdx));
                assertEquals(7.0f, payload.axisBucketMaxY(tinyIdx));
                assertEquals(8.0f, payload.axisBucketMaxZ(tinyIdx));

                // Cutout: solo tiny dir 3 stays directional, tiny slot remains 0
                assertEquals(4, payload.axisBucketCount(SectionMeshPayload.AXIS_BUCKET_CUTOUT_BASE + 3));
                assertEquals(0, payload.axisBucketCount(
                    SectionMeshPayload.AXIS_BUCKET_CUTOUT_BASE + SectionMeshPayload.AXIS_BUCKET_TINY_OFFSET));

                // ClusterMeta count shrunk from 5 (1 large + 3 tiny + 1 cutout) to 3 (1 large + 1 combined tiny + 1 cutout)
                assertEquals(3, payload.clusterMetaCount());
                long meta0 = payload.clusterMetaPtr();
                long meta1 = meta0 + ClusterMetaLayout.SIZE_BYTES;
                long meta2 = meta0 + 2L * ClusterMetaLayout.SIZE_BYTES;

                assertTrue((ClusterMetaLayout.readFlags(meta0) & ClusterMetaLayout.FLAG_HAS_FACE_DIR) != 0);
                assertEquals(1, ClusterMetaLayout.readFaceDir(meta0));
                assertEquals(20, ClusterMetaLayout.readPrimCount(meta0));

                assertEquals(0, ClusterMetaLayout.readFlags(meta1) & ClusterMetaLayout.FLAG_HAS_FACE_DIR);
                assertEquals(6, ClusterMetaLayout.readPrimCount(meta1));

                assertTrue((ClusterMetaLayout.readFlags(meta2) & ClusterMetaLayout.FLAG_HAS_FACE_DIR) != 0);
                assertEquals(3, ClusterMetaLayout.readFaceDir(meta2));
                assertEquals(4, ClusterMetaLayout.readPrimCount(meta2));
            }
        }
    }

    private static float[] decodeQuadBounds(int x, int y, int z, int w, int h, int faceDir) {
        float ox = x;
        float oy = y;
        float oz = z;
        float ux = 0.0f, uy = 0.0f, uz = 0.0f;
        float vx = 0.0f, vy = 0.0f, vz = 0.0f;
        switch (faceDir) {
            case 0 -> { ux = 1.0f; vz = 1.0f; }
            case 1 -> { oy += 1.0f; oz += h; ux = 1.0f; vz = -1.0f; }
            case 2 -> { ox += w; ux = -1.0f; vy = 1.0f; }
            case 3 -> { oz += 1.0f; ux = 1.0f; vy = 1.0f; }
            case 4 -> { uz = 1.0f; vy = 1.0f; }
            default -> { ox += 1.0f; oz += w; uz = -1.0f; vy = 1.0f; }
        }
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < 4; c++) {
            float cx = c & 1;
            float cy = (c >>> 1) & 1;
            float px = ox + ux * (cx * w) + vx * (cy * h);
            float py = oy + uy * (cx * w) + vy * (cy * h);
            float pz = oz + uz * (cx * w) + vz * (cy * h);
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            minZ = Math.min(minZ, pz);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
            maxZ = Math.max(maxZ, pz);
        }
        return new float[]{minX, minY, minZ, maxX, maxY, maxZ};
    }
}
