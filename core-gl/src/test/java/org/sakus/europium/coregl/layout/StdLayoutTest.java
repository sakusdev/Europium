package org.sakus.europium.coregl.layout;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.*;

class StdLayoutTest {

    @Test
    void frameUboStd140LayoutAndRoundtrip() {
        assertEquals(16, FrameUboLayout.ALIGNMENT);
        assertEquals(288, FrameUboLayout.SIZE_BYTES);
        assertEquals(0, FrameUboLayout.OFFSET_CURR_VIEW_PROJ);
        assertEquals(64, FrameUboLayout.OFFSET_PREV_VIEW_PROJ);
        assertEquals(128, FrameUboLayout.OFFSET_INV_CURR_VIEW_PROJ);
        assertEquals(192, FrameUboLayout.OFFSET_CAM_BLOCK);
        assertEquals(208, FrameUboLayout.OFFSET_CAM_FRAC);
        assertEquals(224, FrameUboLayout.OFFSET_CAM_DELTA_TO_PREV);
        assertEquals(240, FrameUboLayout.OFFSET_SUN_DIR_INTENSITY);
        assertEquals(256, FrameUboLayout.OFFSET_JITTER_AND_RES);
        assertEquals(272, FrameUboLayout.OFFSET_CURR_TICK);
        assertEquals(276, FrameUboLayout.OFFSET_PARTIAL_TICK);
        assertEquals(280, FrameUboLayout.OFFSET_DRS_SCALE);
        assertEquals(284, FrameUboLayout.OFFSET_FRAME_INDEX);

        long ptr = MemoryUtil.nmemCalloc(1, FrameUboLayout.SIZE_BYTES);
        try {
            FrameUboLayout.writeCamBlock(ptr, 1_000_032, 64, -2_500_000);
            FrameUboLayout.writeCamFrac(ptr, 0.25f, 0.75f, 0.125f);
            FrameUboLayout.writeCamDeltaToPrev(ptr, -0.5f, 0.0f, 1.25f);

            float[] vp = new float[16];
            float[] ivp = new float[16];
            float[] pvp = new float[16];
            for (int i = 0; i < 16; i++) {
                vp[i] = i + 1.0f;
                ivp[i] = (i + 1) * 0.5f;
                pvp[i] = (i + 1) * -1.0f;
            }
            FrameUboLayout.writeMatrix(ptr, FrameUboLayout.OFFSET_CURR_VIEW_PROJ, vp);
            FrameUboLayout.writeMatrix(ptr, FrameUboLayout.OFFSET_PREV_VIEW_PROJ, pvp);
            FrameUboLayout.writeMatrix(ptr, FrameUboLayout.OFFSET_INV_CURR_VIEW_PROJ, ivp);
            FrameUboLayout.writeSunDirAndIntensity(ptr, 0.3f, 0.9f, -0.3f, 1.5f);
            FrameUboLayout.writeTimingAndViewport(ptr, 123456, 0.625f, 0.85f, 42, 0.25f, -0.25f, 2560.0f, 1440.0f);

            assertEquals(1_000_032, FrameUboLayout.readCamBlockX(ptr));
            assertEquals(64, FrameUboLayout.readCamBlockY(ptr));
            assertEquals(-2_500_000, FrameUboLayout.readCamBlockZ(ptr));
            assertEquals(0.25f, FrameUboLayout.readCamFracX(ptr), 1e-6f);
            assertEquals(0.75f, FrameUboLayout.readCamFracY(ptr), 1e-6f);
            assertEquals(0.125f, FrameUboLayout.readCamFracZ(ptr), 1e-6f);
            assertEquals(-0.5f, FrameUboLayout.readCamDeltaToPrevX(ptr), 1e-6f);
            assertEquals(0.0f, FrameUboLayout.readCamDeltaToPrevY(ptr), 1e-6f);
            assertEquals(1.25f, FrameUboLayout.readCamDeltaToPrevZ(ptr), 1e-6f);

            for (int i = 0; i < 16; i++) {
                assertEquals(vp[i], FrameUboLayout.readMatrixElement(ptr, FrameUboLayout.OFFSET_CURR_VIEW_PROJ, i), 1e-6f);
                assertEquals(pvp[i], FrameUboLayout.readMatrixElement(ptr, FrameUboLayout.OFFSET_PREV_VIEW_PROJ, i), 1e-6f);
                assertEquals(ivp[i], FrameUboLayout.readMatrixElement(ptr, FrameUboLayout.OFFSET_INV_CURR_VIEW_PROJ, i), 1e-6f);
            }
            assertEquals(0.3f, FrameUboLayout.readSunDirX(ptr), 1e-6f);
            assertEquals(0.9f, FrameUboLayout.readSunDirY(ptr), 1e-6f);
            assertEquals(-0.3f, FrameUboLayout.readSunDirZ(ptr), 1e-6f);
            assertEquals(1.5f, FrameUboLayout.readSunIntensity(ptr), 1e-6f);
            assertEquals(123456, FrameUboLayout.readCurrTick(ptr));
            assertEquals(0.625f, FrameUboLayout.readPartialTick(ptr), 1e-6f);
            assertEquals(0.85f, FrameUboLayout.readDrsScale(ptr), 1e-6f);
            assertEquals(42, FrameUboLayout.readFrameIndex(ptr));
            assertEquals(0.25f, FrameUboLayout.readJitterX(ptr), 1e-6f);
            assertEquals(-0.25f, FrameUboLayout.readJitterY(ptr), 1e-6f);
            assertEquals(2560.0f, FrameUboLayout.readScreenWidth(ptr), 1e-6f);
            assertEquals(1440.0f, FrameUboLayout.readScreenHeight(ptr), 1e-6f);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void packedAxisQuadStd430LayoutAndRoundtrip() {
        assertEquals(4, PackedAxisQuadLayout.ALIGNMENT);
        assertEquals(12, PackedAxisQuadLayout.SIZE_BYTES);
        assertEquals(0, PackedAxisQuadLayout.OFFSET_POS_AND_SIZE);
        assertEquals(4, PackedAxisQuadLayout.OFFSET_MATERIAL_AND_UV);
        assertEquals(8, PackedAxisQuadLayout.OFFSET_SECTION_AND_META);

        long ptr = MemoryUtil.nmemCalloc(1, PackedAxisQuadLayout.SIZE_BYTES);
        try {
            PackedAxisQuadLayout.write(
                ptr, 3, 12, 7, 16, 8, 5, true, 0xA5, 4096, 0x3F12, 0xABCDE, 0x7E1
            );

            int w0 = PackedAxisQuadLayout.readPosAndSize(ptr);
            int w1 = PackedAxisQuadLayout.readMaterialAndUv(ptr);
            int w2 = PackedAxisQuadLayout.readSectionAndMeta(ptr);

            assertEquals(3, PackedAxisQuadLayout.unpackX(w0));
            assertEquals(12, PackedAxisQuadLayout.unpackY(w0));
            assertEquals(7, PackedAxisQuadLayout.unpackZ(w0));
            assertEquals(16, PackedAxisQuadLayout.unpackWidth(w0));
            assertEquals(8, PackedAxisQuadLayout.unpackHeight(w0));
            assertEquals(5, PackedAxisQuadLayout.unpackFaceDir(w0));
            assertTrue(PackedAxisQuadLayout.unpackRotHashFlag(w0));
            assertEquals(0xA5, PackedAxisQuadLayout.unpackFlags(w0));
            assertEquals(4096, PackedAxisQuadLayout.unpackMaterialId(w1));
            assertEquals(0x3F12, PackedAxisQuadLayout.unpackUvOffsetPack(w1));
            assertEquals(0xABCDE, PackedAxisQuadLayout.unpackChunkSectionId(w2));
            assertEquals(0x7E1, PackedAxisQuadLayout.unpackSubFlags(w2));

            // Phase 2D: tintType fits in flags bits 5..6 without disturbing cutout/uvOrient/leaf
            int tintFlags = PackedAxisQuadLayout.packFlags(
                true, PackedAxisQuadLayout.UV_ORIENT_FLIP_V | PackedAxisQuadLayout.UV_ORIENT_SWAP_UV, true,
                PackedAxisQuadLayout.TINT_FOLIAGE
            );
            int packedTint = PackedAxisQuadLayout.packPosAndSize(1, 2, 3, 4, 5, 1, false, tintFlags);
            assertEquals(PackedAxisQuadLayout.TINT_FOLIAGE, PackedAxisQuadLayout.unpackTintType(packedTint));
            assertEquals(
                PackedAxisQuadLayout.UV_ORIENT_FLIP_V | PackedAxisQuadLayout.UV_ORIENT_SWAP_UV,
                PackedAxisQuadLayout.unpackUvOrient(packedTint)
            );
            assertEquals(1, MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED);
            assertEquals(2, MaterialEntryLayout.PBR_FLAG_BC7);
            assertEquals(4, MaterialEntryLayout.PBR_FLAG_INTERPOLATED_ANIM);
            assertEquals(0xFFFF, MaterialEntryLayout.BUCKET_LEGACY_ATLAS);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void subVoxelQuadC1Std430LayoutAndRoundtrip() {
        assertEquals(4, SubVoxelQuadLayout.ALIGNMENT);
        assertEquals(32, SubVoxelQuadLayout.SIZE_BYTES);
        for (int i = 0; i < 8; i++) {
            assertEquals(i * 4, i * 4);
        }
        assertEquals(0, SubVoxelQuadLayout.OFFSET_W0);
        assertEquals(4, SubVoxelQuadLayout.OFFSET_W1);
        assertEquals(8, SubVoxelQuadLayout.OFFSET_W2);
        assertEquals(12, SubVoxelQuadLayout.OFFSET_W3);
        assertEquals(16, SubVoxelQuadLayout.OFFSET_W4);
        assertEquals(20, SubVoxelQuadLayout.OFFSET_W5);
        assertEquals(24, SubVoxelQuadLayout.OFFSET_W6);
        assertEquals(28, SubVoxelQuadLayout.OFFSET_W7);

        long ptr = MemoryUtil.nmemCalloc(1, SubVoxelQuadLayout.SIZE_BYTES);
        try {
            float p0x = -7.5f;
            float p0y = 15.25f;
            float p0z = 23.99f;
            float e1x = 12.5f;
            float e1y = -15.75f;
            float e1z = 0.0625f;
            float e2x = -0.125f;
            float e2y = 8.0f;
            float e2z = -4.5f;
            int sectionId = 0xFFFFF; // max 20-bit ID
            int flags = SubVoxelQuadLayout.FLAG_CUTOUT | SubVoxelQuadLayout.FLAG_DOUBLE_SIDED | SubVoxelQuadLayout.FLAG_EMISSIVE;

            SubVoxelQuadLayout.write(
                ptr,
                p0x, p0y, p0z,
                e1x, e1y, e1z,
                e2x, e2y, e2z,
                51234,
                0.0f, 0.25f, 0.5f, 0.75f, 1.0f, 0.125f,
                2,
                sectionId,
                flags
            );

            assertEquals(p0x, SubVoxelQuadLayout.readP0X(ptr), 1.0f / 2048.0f);
            assertEquals(p0y, SubVoxelQuadLayout.readP0Y(ptr), 1.0f / 2048.0f);
            assertEquals(p0z, SubVoxelQuadLayout.readP0Z(ptr), 1.0f / 2048.0f);
            assertEquals(e1x, SubVoxelQuadLayout.readE1X(ptr), 1.0f / 2048.0f);
            assertEquals(e1y, SubVoxelQuadLayout.readE1Y(ptr), 1.0f / 2048.0f);
            assertEquals(e1z, SubVoxelQuadLayout.readE1Z(ptr), 1.0f / 2048.0f);
            assertEquals(e2x, SubVoxelQuadLayout.readE2X(ptr), 1.0f / 2048.0f);
            assertEquals(e2y, SubVoxelQuadLayout.readE2Y(ptr), 1.0f / 2048.0f);
            assertEquals(e2z, SubVoxelQuadLayout.readE2Z(ptr), 1.0f / 2048.0f);
            assertEquals(51234, SubVoxelQuadLayout.readMaterialId(ptr));
            assertEquals(0.0f, SubVoxelQuadLayout.readU0(ptr), 1.0f / 1023.0f);
            assertEquals(0.25f, SubVoxelQuadLayout.readV0(ptr), 1.0f / 1023.0f);
            assertEquals(0.5f, SubVoxelQuadLayout.readU1(ptr), 1.0f / 1023.0f);
            assertEquals(0.75f, SubVoxelQuadLayout.readV1(ptr), 1.0f / 1023.0f);
            assertEquals(1.0f, SubVoxelQuadLayout.readU2(ptr), 1.0f / 1023.0f);
            assertEquals(0.125f, SubVoxelQuadLayout.readV2(ptr), 1.0f / 1023.0f);
            assertEquals(2, SubVoxelQuadLayout.readTintType(ptr));
            assertEquals(sectionId, SubVoxelQuadLayout.readChunkSectionId(ptr));
            assertEquals(flags, SubVoxelQuadLayout.readFlags(ptr));
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void translucentQuadM1Std430LayoutAndRoundtrip() {
        assertEquals(4, TranslucentQuadLayout.ALIGNMENT);
        assertEquals(32, TranslucentQuadLayout.SIZE_BYTES);
        assertEquals(28, TranslucentQuadLayout.OFFSET_W7);

        long ptr = MemoryUtil.nmemCalloc(1, TranslucentQuadLayout.SIZE_BYTES);
        try {
            int flags = TranslucentQuadLayout.FLAG_IS_FLUID | TranslucentQuadLayout.FLAG_IS_WATER;
            TranslucentQuadLayout.write(
                ptr,
                1.0f, 14.875f, 2.0f,
                1.0f, 0.0f, 0.0f,
                0.0f, -0.125f, 1.0f,
                777,
                0.875f, 0.75f, 0.5f, 0.25f,
                -0.57f, 0.85f,
                0.25f, 0.5f, 0.75f, 1.0f,
                123456,
                flags
            );

            assertEquals(1.0f, TranslucentQuadLayout.readP0X(ptr), 1e-3f);
            assertEquals(14.875f, TranslucentQuadLayout.readP0Y(ptr), 1e-3f);
            assertEquals(2.0f, TranslucentQuadLayout.readP0Z(ptr), 1e-3f);
            assertEquals(777, TranslucentQuadLayout.readMaterialId(ptr));
            assertEquals(0.875f, TranslucentQuadLayout.readHeight(ptr, 0), 1.0f / 255.0f);
            assertEquals(0.75f, TranslucentQuadLayout.readHeight(ptr, 1), 1.0f / 255.0f);
            assertEquals(0.5f, TranslucentQuadLayout.readHeight(ptr, 2), 1.0f / 255.0f);
            assertEquals(0.25f, TranslucentQuadLayout.readHeight(ptr, 3), 1.0f / 255.0f);
            assertEquals(-0.57f, TranslucentQuadLayout.readFlowX(ptr), 1.0f / 7.0f);
            assertEquals(0.85f, TranslucentQuadLayout.readFlowY(ptr), 1.0f / 7.0f);
            assertEquals(0.25f, TranslucentQuadLayout.readU0(ptr), 1.0f / 63.0f);
            assertEquals(0.5f, TranslucentQuadLayout.readV0(ptr), 1.0f / 63.0f);
            assertEquals(0.75f, TranslucentQuadLayout.readDu(ptr), 1.0f / 63.0f);
            assertEquals(1.0f, TranslucentQuadLayout.readDv(ptr), 1.0f / 63.0f);
            assertEquals(123456, TranslucentQuadLayout.readChunkSectionId(ptr));
            assertEquals(flags, TranslucentQuadLayout.readFlags(ptr));
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void clusterMetaStd430LayoutAndRoundtrip() {
        assertEquals(4, ClusterMetaLayout.ALIGNMENT);
        assertEquals(32, ClusterMetaLayout.SIZE_BYTES);
        assertEquals(0, ClusterMetaLayout.OFFSET_LAYER_AND_FLAGS);
        assertEquals(4, ClusterMetaLayout.OFFSET_PRIMITIVE_OFFSET);
        assertEquals(8, ClusterMetaLayout.OFFSET_INSTANCE_OR_CHUNK);
        assertEquals(12, ClusterMetaLayout.OFFSET_NORMAL_CONE_PACK);
        assertEquals(16, ClusterMetaLayout.OFFSET_AABB_MIN_X);
        assertEquals(20, ClusterMetaLayout.OFFSET_AABB_MIN_Y);
        assertEquals(24, ClusterMetaLayout.OFFSET_AABB_MIN_Z);
        assertEquals(28, ClusterMetaLayout.OFFSET_AABB_EXTENT_PACK);

        long ptr = MemoryUtil.nmemCalloc(1, ClusterMetaLayout.SIZE_BYTES);
        try {
            int layerAndFlags = ClusterMetaLayout.packLayerAndFlags(2, 4, 128, 0x1234);
            // 1.01 blocks -> ceil(1.01 * 32) = 33 -> 33/32 = 1.03125 (conservative upper bound)
            int extentPack = ClusterMetaLayout.packAabbExtent(1.01f, 16.0f, 31.95f);

            ClusterMetaLayout.write(ptr, layerAndFlags, 9001, 4242, 0x11223344, -2.5f, 0.0f, 12.25f, extentPack);

            assertEquals(2, ClusterMetaLayout.readLayerId(ptr));
            assertEquals(4, ClusterMetaLayout.readFaceDir(ptr));
            assertEquals(128, ClusterMetaLayout.readPrimCount(ptr));
            assertEquals(0x1234, ClusterMetaLayout.readFlags(ptr));
            assertEquals(9001, ClusterMetaLayout.readPrimitiveOffset(ptr));
            assertEquals(4242, ClusterMetaLayout.readInstanceOrChunk(ptr));
            assertEquals(0x11223344, ClusterMetaLayout.readNormalConePack(ptr));
            assertEquals(-2.5f, ClusterMetaLayout.readAabbMinX(ptr), 1e-6f);
            assertEquals(0.0f, ClusterMetaLayout.readAabbMinY(ptr), 1e-6f);
            assertEquals(12.25f, ClusterMetaLayout.readAabbMinZ(ptr), 1e-6f);
            assertTrue(ClusterMetaLayout.readExtentX(ptr) >= 1.01f);
            assertEquals(16.0f, ClusterMetaLayout.readExtentY(ptr), 1e-6f);
            assertTrue(ClusterMetaLayout.readExtentZ(ptr) >= 31.95f);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void sectionInfoC3C5Std430LayoutAndRoundtrip() {
        assertEquals(16, SectionInfoLayout.ALIGNMENT);
        assertEquals(16, SectionInfoLayout.SIZE_BYTES);
        assertEquals(0, SectionInfoLayout.OFFSET_ORIGIN_X);
        assertEquals(4, SectionInfoLayout.OFFSET_ORIGIN_Y);
        assertEquals(8, SectionInfoLayout.OFFSET_ORIGIN_Z);
        assertEquals(12, SectionInfoLayout.OFFSET_LIGHT_ENTRY);

        long ptr = MemoryUtil.nmemCalloc(2, SectionInfoLayout.SIZE_BYTES);
        try {
            int pageEntry = SectionInfoLayout.encodePageLightEntry(24_575);
            SectionInfoLayout.write(ptr, -160, 64, 320, pageEntry);

            long second = ptr + SectionInfoLayout.SIZE_BYTES;
            int uniformEntry = SectionInfoLayout.encodeUniformLightEntry(15, 7);
            SectionInfoLayout.write(second, 16, -64, 0, uniformEntry);

            assertEquals(-160, SectionInfoLayout.readOriginX(ptr));
            assertEquals(64, SectionInfoLayout.readOriginY(ptr));
            assertEquals(320, SectionInfoLayout.readOriginZ(ptr));
            int readPage = SectionInfoLayout.readLightEntry(ptr);
            assertTrue(SectionInfoLayout.isPageAllocated(readPage));
            assertEquals(24_575, SectionInfoLayout.decodePageIndex(readPage));

            assertEquals(16, SectionInfoLayout.readOriginX(second));
            assertEquals(-64, SectionInfoLayout.readOriginY(second));
            assertEquals(0, SectionInfoLayout.readOriginZ(second));
            int readUniform = SectionInfoLayout.readLightEntry(second);
            assertFalse(SectionInfoLayout.isPageAllocated(readUniform));
            assertEquals(15, SectionInfoLayout.decodeSkyLight(readUniform));
            assertEquals(7, SectionInfoLayout.decodeBlockLight(readUniform));

            assertEquals(4096, SectionInfoLayout.PAGE_VOXELS);
            assertEquals(4096, SectionInfoLayout.PAGE_BYTES);
            assertEquals(1024, SectionInfoLayout.PAGE_UINTS);
            assertEquals((5 << 8) | (9 << 4) | 12, SectionInfoLayout.voxelIndex(12, 5, 9));
            byte packedByte = SectionInfoLayout.packLightByte(13, 6);
            assertEquals(13, SectionInfoLayout.decodeSkyFromByte(packedByte));
            assertEquals(6, SectionInfoLayout.decodeBlockFromByte(packedByte));
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void poseTransformM3Std430LayoutAndRoundtrip() {
        assertEquals(16, PoseTransformLayout.ALIGNMENT);
        assertEquals(96, PoseTransformLayout.SIZE_BYTES);
        assertEquals(0, PoseTransformLayout.OFFSET_CURR_ROW0);
        assertEquals(16, PoseTransformLayout.OFFSET_CURR_ROW1);
        assertEquals(32, PoseTransformLayout.OFFSET_CURR_ROW2);
        assertEquals(48, PoseTransformLayout.OFFSET_PREV_ROW0);
        assertEquals(64, PoseTransformLayout.OFFSET_PREV_ROW1);
        assertEquals(80, PoseTransformLayout.OFFSET_PREV_ROW2);

        long ptr = MemoryUtil.nmemCalloc(1, PoseTransformLayout.SIZE_BYTES);
        try {
            float[] curr = {1, 0, 0, 10, 0, 1, 0, 20, 0, 0, 1, 30};
            float[] prev = {1, 0, 0, 9.5f, 0, 1, 0, 20, 0, 0, 1, 30.25f};
            PoseTransformLayout.writeCurrRows(ptr, curr);
            PoseTransformLayout.writePrevRows(ptr, prev);

            assertEquals(10.0f, PoseTransformLayout.readFloat(ptr, PoseTransformLayout.OFFSET_CURR_ROW0, 3), 1e-6f);
            assertEquals(20.0f, PoseTransformLayout.readFloat(ptr, PoseTransformLayout.OFFSET_CURR_ROW1, 3), 1e-6f);
            assertEquals(30.0f, PoseTransformLayout.readFloat(ptr, PoseTransformLayout.OFFSET_CURR_ROW2, 3), 1e-6f);
            assertEquals(9.5f, PoseTransformLayout.readFloat(ptr, PoseTransformLayout.OFFSET_PREV_ROW0, 3), 1e-6f);
            assertEquals(30.25f, PoseTransformLayout.readFloat(ptr, PoseTransformLayout.OFFSET_PREV_ROW2, 3), 1e-6f);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void kineticInstanceM3Std430LayoutAndRoundtrip() {
        assertEquals(16, KineticInstanceLayout.ALIGNMENT);
        assertEquals(64, KineticInstanceLayout.SIZE_BYTES);
        assertEquals(0, KineticInstanceLayout.OFFSET_LOCAL_POS);
        assertEquals(12, KineticInstanceLayout.OFFSET_SECTION_ID);
        assertEquals(16, KineticInstanceLayout.OFFSET_ROT_AXIS);
        assertEquals(28, KineticInstanceLayout.OFFSET_ANGULAR_VEL);
        assertEquals(32, KineticInstanceLayout.OFFSET_BASE_PHASE);
        assertEquals(36, KineticInstanceLayout.OFFSET_BASE_TICK);
        assertEquals(40, KineticInstanceLayout.OFFSET_PREV_ANGULAR_VEL);
        assertEquals(44, KineticInstanceLayout.OFFSET_MESHLET_BASE);
        assertEquals(48, KineticInstanceLayout.OFFSET_MATERIAL_ID);
        assertEquals(52, KineticInstanceLayout.OFFSET_LIGHT_PACKED);
        assertEquals(56, KineticInstanceLayout.OFFSET_FLAGS);
        assertEquals(60, KineticInstanceLayout.OFFSET_PAD);

        long ptr = MemoryUtil.nmemCalloc(1, KineticInstanceLayout.SIZE_BYTES);
        try {
            KineticInstanceLayout.write(
                ptr,
                4.5f, 8.5f, 12.5f, 888,
                0.0f, 1.0f, 0.0f, 0.125f,
                1.25f, 50000, 0.0625f, 32,
                99, 0xF5, 0x3
            );

            assertEquals(4.5f, KineticInstanceLayout.readLocalPosX(ptr), 1e-6f);
            assertEquals(8.5f, KineticInstanceLayout.readLocalPosY(ptr), 1e-6f);
            assertEquals(12.5f, KineticInstanceLayout.readLocalPosZ(ptr), 1e-6f);
            assertEquals(888, KineticInstanceLayout.readSectionId(ptr));
            assertEquals(1.0f, KineticInstanceLayout.readRotAxisY(ptr), 1e-6f);
            assertEquals(0.125f, KineticInstanceLayout.readAngularVel(ptr), 1e-6f);
            assertEquals(1.25f, KineticInstanceLayout.readBasePhase(ptr), 1e-6f);
            assertEquals(50000, KineticInstanceLayout.readBaseTick(ptr));
            assertEquals(0.0625f, KineticInstanceLayout.readPrevAngularVel(ptr), 1e-6f);
            assertEquals(32, KineticInstanceLayout.readMeshletBase(ptr));
            assertEquals(99, KineticInstanceLayout.readMaterialId(ptr));
            assertEquals(0xF5, KineticInstanceLayout.readLightPacked(ptr));
            assertEquals(0x3, KineticInstanceLayout.readFlags(ptr));

            float phase = KineticInstanceLayout.computePhase(1.0f, 0.25f, 50000, 50004, 0.5f);
            assertEquals(1.0f + 0.25f * 4.5f, phase, 1e-5f);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void voxelSectionMaskStd430LayoutAndMortonRoundtrip() {
        assertEquals(8, VoxelSectionMaskLayout.ALIGNMENT);
        assertEquals(520, VoxelSectionMaskLayout.SIZE_BYTES);
        assertEquals(0, VoxelSectionMaskLayout.OFFSET_SUMMARY);
        assertEquals(8, VoxelSectionMaskLayout.OFFSET_BRICKS);
        assertEquals(64, VoxelSectionMaskLayout.BRICK_COUNT);

        long ptr = MemoryUtil.nmemCalloc(1, VoxelSectionMaskLayout.SIZE_BYTES);
        try {
            assertEquals(0L, VoxelSectionMaskLayout.readSummaryMask(ptr));
            assertFalse(VoxelSectionMaskLayout.getVoxel(ptr, 5, 9, 13));

            VoxelSectionMaskLayout.setVoxel(ptr, 5, 9, 13, true);
            assertTrue(VoxelSectionMaskLayout.getVoxel(ptr, 5, 9, 13));
            assertNotEquals(0L, VoxelSectionMaskLayout.readSummaryMask(ptr));
            int brickIdx = VoxelSectionMaskLayout.morton4x4x4(5 >>> 2, 9 >>> 2, 13 >>> 2);
            assertNotEquals(0L, VoxelSectionMaskLayout.readBrickMask(ptr, brickIdx));

            VoxelSectionMaskLayout.setVoxel(ptr, 5, 9, 13, false);
            assertFalse(VoxelSectionMaskLayout.getVoxel(ptr, 5, 9, 13));
            assertEquals(0L, VoxelSectionMaskLayout.readSummaryMask(ptr));
            assertEquals(0L, VoxelSectionMaskLayout.readBrickMask(ptr, brickIdx));
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void materialEntryStd430LayoutAndRoundtrip() {
        assertEquals(16, MaterialEntryLayout.ALIGNMENT);
        assertEquals(48, MaterialEntryLayout.SIZE_BYTES);
        assertEquals(0, MaterialEntryLayout.OFFSET_BUCKET_ID);
        assertEquals(4, MaterialEntryLayout.OFFSET_BASE_LAYER);
        assertEquals(8, MaterialEntryLayout.OFFSET_FRAME_COUNT);
        assertEquals(12, MaterialEntryLayout.OFFSET_FRAME_TIME);
        assertEquals(16, MaterialEntryLayout.OFFSET_PBR_FLAGS);
        assertEquals(20, MaterialEntryLayout.OFFSET_ALPHA_CUTOFF);
        assertEquals(24, MaterialEntryLayout.OFFSET_TINT_PACKED);
        assertEquals(28, MaterialEntryLayout.OFFSET_PAD0);
        assertEquals(32, MaterialEntryLayout.OFFSET_ATLAS_UV_RECT);

        long ptr = MemoryUtil.nmemCalloc(1, MaterialEntryLayout.SIZE_BYTES);
        try {
            MaterialEntryLayout.write(
                ptr,
                2,
                145,
                8,
                2.5f,
                0x1D,
                0.5f,
                0xFF3A7C21,
                0.125f,
                0.25f,
                0.0625f,
                0.03125f
            );

            assertEquals(2, MaterialEntryLayout.readBucketId(ptr));
            assertEquals(145, MaterialEntryLayout.readBaseLayer(ptr));
            assertEquals(8, MaterialEntryLayout.readFrameCount(ptr));
            assertEquals(2.5f, MaterialEntryLayout.readFrameTime(ptr), 1e-6f);
            assertEquals(0x1D, MaterialEntryLayout.readPbrFlags(ptr));
            assertEquals(0.5f, MaterialEntryLayout.readAlphaCutoff(ptr), 1e-6f);
            assertEquals(0xFF3A7C21, MaterialEntryLayout.readTintPacked(ptr));
            assertEquals(0, MaterialEntryLayout.readPad0(ptr));
            assertEquals(0.125f, MaterialEntryLayout.readAtlasUMin(ptr), 1e-6f);
            assertEquals(0.25f, MaterialEntryLayout.readAtlasVMin(ptr), 1e-6f);
            assertEquals(0.0625f, MaterialEntryLayout.readAtlasUSpan(ptr), 1e-6f);
            assertEquals(0.03125f, MaterialEntryLayout.readAtlasVSpan(ptr), 1e-6f);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }

    @Test
    void packedAxisAndSubVoxelLightAndOrientPackingHelpers() {
        int flags = PackedAxisQuadLayout.packFlags(true, PackedAxisQuadLayout.UV_ORIENT_FLIP_V | PackedAxisQuadLayout.UV_ORIENT_SWAP_UV);
        int posAndSize = PackedAxisQuadLayout.packPosAndSize(1, 2, 3, 1, 1, 3, false, flags);
        assertEquals(flags, PackedAxisQuadLayout.unpackFlags(posAndSize));
        assertEquals(
            PackedAxisQuadLayout.UV_ORIENT_FLIP_V | PackedAxisQuadLayout.UV_ORIENT_SWAP_UV,
            PackedAxisQuadLayout.unpackUvOrient(posAndSize)
        );
        int lightSubFlags = PackedAxisQuadLayout.packQuadLightSubFlags(13, 7);
        assertEquals(0x1D7, lightSubFlags);

        int subFlags12 = SubVoxelQuadLayout.packFlagsWithLight(
            SubVoxelQuadLayout.FLAG_CUTOUT | SubVoxelQuadLayout.FLAG_NO_SHADE,
            11,
            14
        );
        assertEquals(0xBE9, subFlags12);
        assertTrue((SubVoxelQuadLayout.W6_FLAG_HAS_QUAD_LIGHT & (1 << 30)) != 0);
    }
}
