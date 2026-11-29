package com.irisoptimize.bridge.meshing;

import com.irisoptimize.coregl.layout.ClusterMetaLayout;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.coregl.layout.SubVoxelQuadLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SectionQuadClassifierTest {

    private static final class RecordingSink implements SectionQuadClassifier.QuadSink {
        record AxisRecord(int posAndSize, int materialAndUv, int sectionAndMeta, boolean cutout) {}
        record SubRecord(int w0, int w1, int w2, int w3, int w4, int w5, int w6, int w7, boolean cutout) {}

        final List<AxisRecord> axisQuads = new ArrayList<>();
        final List<SubRecord> subQuads = new ArrayList<>();

        @Override
        public void acceptPackedAxis(
            int posAndSize,
            int materialAndUv,
            int sectionAndMeta,
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ,
            int faceDir,
            boolean cutout
        ) {
            axisQuads.add(new AxisRecord(posAndSize, materialAndUv, sectionAndMeta, cutout));
        }

        @Override
        public void acceptSubVoxel(
            int w0,
            int w1,
            int w2,
            int w3,
            int w4,
            int w5,
            int w6,
            int w7,
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ,
            boolean cutout
        ) {
            subQuads.add(new SubRecord(w0, w1, w2, w3, w4, w5, w6, w7, cutout));
        }
    }

    @Test
    void classifiesCanonicalFullBlockFaceIntoPackedAxisQuad() {
        RecordingSink sink = new RecordingSink();
        int sectionId = 0xABCDE; // 20-bit ID
        int materialId = 17;

        // +Z face at block (2, 4, 7), z=8 plane, CCW loop v0->v1->v2->v3 matching decodeAxisQuadCorner
        int kind = SectionQuadClassifier.classifyAndEmit(
            2.0f, 4.0f, 8.0f, 0.0f, 0.0f,
            3.0f, 4.0f, 8.0f, 1.0f, 0.0f,
            3.0f, 5.0f, 8.0f, 1.0f, 1.0f,
            2.0f, 5.0f, 8.0f, 0.0f, 1.0f,
            materialId,
            sectionId,
            0,
            false,
            false,
            false,
            false,
            sink
        );

        assertEquals(SectionQuadClassifier.KIND_PACKED_AXIS, kind);
        assertEquals(1, sink.axisQuads.size());
        assertTrue(sink.subQuads.isEmpty());

        RecordingSink.AxisRecord rec = sink.axisQuads.get(0);
        assertFalse(rec.cutout());
        assertEquals(2, PackedAxisQuadLayout.unpackX(rec.posAndSize()));
        assertEquals(4, PackedAxisQuadLayout.unpackY(rec.posAndSize()));
        assertEquals(7, PackedAxisQuadLayout.unpackZ(rec.posAndSize()));
        assertEquals(1, PackedAxisQuadLayout.unpackWidth(rec.posAndSize()));
        assertEquals(1, PackedAxisQuadLayout.unpackHeight(rec.posAndSize()));
        assertEquals(SectionQuadClassifier.FACE_POS_Z, PackedAxisQuadLayout.unpackFaceDir(rec.posAndSize()));
        assertEquals(materialId, PackedAxisQuadLayout.unpackMaterialId(rec.materialAndUv()));
        assertEquals(sectionId, PackedAxisQuadLayout.unpackChunkSectionId(rec.sectionAndMeta()));
    }

    @Test
    void classifiesSubVoxelSlabAndCutoutIntoSubVoxelQuadC1() {
        RecordingSink sink = new RecordingSink();
        int sectionId = 0x54321;
        int materialId = 42;

        // Half-slab top face at y=0.5 in [-8, 24) range + cutout/emissive flags
        int kind = SectionQuadClassifier.classifyAndEmit(
            1.0f, 0.5f, 3.0f, 0.0f, 0.0f,
            1.0f, 0.5f, 2.0f, 1.0f, 0.0f,
            2.0f, 0.5f, 2.0f, 1.0f, 1.0f,
            2.0f, 0.5f, 3.0f, 0.0f, 1.0f,
            materialId,
            sectionId,
            1,
            true,
            true,
            true,
            false,
            sink
        );

        assertEquals(SectionQuadClassifier.KIND_SUB_VOXEL, kind);
        assertTrue(sink.axisQuads.isEmpty());
        assertEquals(1, sink.subQuads.size());

        RecordingSink.SubRecord sub = sink.subQuads.get(0);
        assertTrue(sub.cutout());

        long ptr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
        try {
            SubVoxelQuadLayout.writeWords(ptr, sub.w0(), sub.w1(), sub.w2(), sub.w3(), sub.w4(), sub.w5(), sub.w6(), sub.w7());
            assertEquals(1.0f, SubVoxelQuadLayout.readP0X(ptr), 1.0f / 2048.0f);
            assertEquals(0.5f, SubVoxelQuadLayout.readP0Y(ptr), 1.0f / 2048.0f);
            assertEquals(3.0f, SubVoxelQuadLayout.readP0Z(ptr), 1.0f / 2048.0f);
            assertEquals(0.0f, SubVoxelQuadLayout.readE1X(ptr), 1.0f / 2048.0f);
            assertEquals(-1.0f, SubVoxelQuadLayout.readE1Z(ptr), 1.0f / 2048.0f);
            assertEquals(1.0f, SubVoxelQuadLayout.readE2X(ptr), 1.0f / 2048.0f);
            assertEquals(materialId, SubVoxelQuadLayout.readMaterialId(ptr));
            assertEquals(sectionId, SubVoxelQuadLayout.readChunkSectionId(ptr));
            assertEquals(1, SubVoxelQuadLayout.readTintType(ptr));
            int expectedFlags = SubVoxelQuadLayout.FLAG_CUTOUT
                | SubVoxelQuadLayout.FLAG_DOUBLE_SIDED
                | SubVoxelQuadLayout.FLAG_EMISSIVE;
            assertEquals(expectedFlags, SubVoxelQuadLayout.readFlags(ptr));
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void payloadBuildsClustersUnder128LimitPatchesSectionIdAndClosesCleanly() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
        int matOpaque = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
        int matCutout = mapper.getOrRegister(0.25f, 0.0f, 0.25f, 0.25f, 0.5f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);

        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)) {
            ctx.beginSection(3, -1, 7);

            // Emit 130 opaque axis quads (should produce 2 clusters: 128 + 2) and 1 cutout sub-voxel quad
            for (int i = 0; i < 130; i++) {
                int bx = i & 15;
                int by = (i >>> 4) & 15;
                SectionQuadClassifier.classifyAndEmit(
                    bx, by, 1.0f, 0.0f, 0.0f,
                    bx + 1.0f, by, 1.0f, 1.0f, 0.0f,
                    bx + 1.0f, by + 1.0f, 1.0f, 1.0f, 1.0f,
                    bx, by + 1.0f, 1.0f, 0.0f, 1.0f,
                    matOpaque,
                    0,
                    0,
                    false,
                    false,
                    false,
                    false,
                    ctx
                );
            }
            SectionQuadClassifier.classifyAndEmit(
                -2.0f, 0.25f, 0.25f, 0.0f, 0.0f,
                -1.0f, 0.25f, 0.25f, 1.0f, 0.0f,
                -1.0f, 1.25f, 0.25f, 1.0f, 1.0f,
                -2.0f, 1.25f, 0.25f, 0.0f, 1.0f,
                matCutout,
                0,
                0,
                true,
                false,
                false,
                false,
                ctx
            );

            try (SectionMeshPayload payload = ctx.buildPayloadAndReset()) {
                assertNotNull(payload);
                assertEquals(3, payload.secX());
                assertEquals(-1, payload.secY());
                assertEquals(7, payload.secZ());
                assertEquals(130, payload.axisOpaqueCount());
                assertEquals(0, payload.axisCutoutCount());
                assertEquals(0, payload.subVoxelOpaqueCount());
                assertEquals(1, payload.subVoxelCutoutCount());
                assertEquals(3, payload.clusterMetaCount());

                int targetSectionId = 0x12345;
                payload.patchSectionId(targetSectionId);

                assertEquals(
                    targetSectionId,
                    PackedAxisQuadLayout.unpackChunkSectionId(PackedAxisQuadLayout.readSectionAndMeta(payload.axisOpaquePtr()))
                );
                assertEquals(
                    targetSectionId,
                    SubVoxelQuadLayout.readChunkSectionId(payload.subVoxelCutoutPtr())
                );
                assertEquals(128, ClusterMetaLayout.readPrimCount(payload.clusterMetaPtr()));
                assertEquals(
                    2,
                    ClusterMetaLayout.readPrimCount(payload.clusterMetaPtr() + ClusterMetaLayout.SIZE_BYTES)
                );
                assertEquals(
                    1,
                    ClusterMetaLayout.readPrimCount(payload.clusterMetaPtr() + 2L * ClusterMetaLayout.SIZE_BYTES)
                );
                assertEquals(targetSectionId, ClusterMetaLayout.readInstanceOrChunk(payload.clusterMetaPtr()));
            }
        }
    }
}
