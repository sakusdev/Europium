package com.irisoptimize.pipeline.section;

import com.irisoptimize.coregl.layout.FrameUboLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.*;

class SectionTableManagerTest {

    @Test
    void allocatesFreesAndReuses20BitSectionIdsAndHandlesRingEviction() {
        try (SectionTableManager mgr = new SectionTableManager(64, 4, 4, 4)) {
            int lightA = SectionInfoLayout.encodeUniformLightEntry(15, 3);
            int id1 = mgr.loadSection(62_500, 4, -100, lightA);
            assertEquals(1, id1);
            assertEquals(id1, mgr.getSectionId(62_500, 4, -100));
            assertEquals(1_000_000, mgr.originBlockX(id1));
            assertEquals(64, mgr.originBlockY(id1));
            assertEquals(-1600, mgr.originBlockZ(id1));
            assertEquals(lightA, mgr.lightEntry(id1));
            assertEquals(1, mgr.dirtyCount());

            // Updating light entry updates off-heap SectionInfo without altering origin
            int lightB = SectionInfoLayout.encodePageLightEntry(42);
            mgr.updateLightEntry(id1, lightB);
            assertEquals(lightB, mgr.lightEntry(id1));
            assertEquals(1_000_000, mgr.originBlockX(id1));

            // Unload frees ID back to stack for reuse
            assertTrue(mgr.unloadSection(62_500, 4, -100));
            assertEquals(SectionTableManager.UNLOADED_SECTION_ID, mgr.getSectionId(62_500, 4, -100));
            assertFalse(mgr.isSectionLoaded(id1));

            int idReused = mgr.loadSection(1, 2, 3, lightA);
            assertEquals(id1, idReused);
            assertTrue(mgr.isSectionLoaded(idReused));

            // Ring wrap collision on same 4x4x4 cell evicts (1, 2, 3) cleanly
            int idWrapped = mgr.loadSection(5, 2, 3, lightA);
            assertEquals(SectionTableManager.UNLOADED_SECTION_ID, mgr.getSectionId(1, 2, 3));
            assertEquals(idWrapped, mgr.getSectionId(5, 2, 3));
            assertEquals(1, mgr.loadedSectionCount());
        }
    }

    @Test
    void cameraRelativeC5IsExactAtLargeCoordinatesAndNeverTouchesSections() {
        try (SectionTableManager mgr = new SectionTableManager(16, 8, 8, 8)) {
            int secX = 62_500; // origin = 1_000_000
            int secY = 4;      // origin = 64
            int secZ = -62_500;// origin = -1_000_000
            int secId = mgr.loadSection(secX, secY, secZ, SectionInfoLayout.encodeUniformLightEntry(15, 0));
            assertEquals(1, mgr.dirtyCount());

            CameraRelativeFrameState frameState = new CameraRelativeFrameState();
            double camX = 1_000_000.375;
            double camY = 65.25;
            double camZ = -999_996.875;
            double prevCamX = 1_000_000.125;
            double prevCamY = 65.25;
            double prevCamZ = -999_997.0;

            frameState.updateLookAtPerspective(
                camX, camY, camZ,
                prevCamX, prevCamY, prevCamZ,
                0.0f, 0.0f, -1.0f,
                0.0f, 1.0f, 0.0f,
                (float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1024.0f
            );
            frameState.setLightingAndTiming(0.2f, 0.9f, 0.3f, 1.0f, 0.0f, 0.0f, 1920.0f, 1080.0f, 100, 0.5f, 1.0f, 1);

            assertEquals(1_000_000, frameState.camBlockX());
            assertEquals(65, frameState.camBlockY());
            assertEquals(-999_997, frameState.camBlockZ());
            assertEquals(0.375f, frameState.camFracX(), 0.0f);
            assertEquals(0.25f, frameState.camFracY(), 0.0f);
            assertEquals(0.125f, frameState.camFracZ(), 0.0f);
            assertEquals(0.25f, frameState.camDeltaToPrevX(), 1e-6f);
            assertEquals(0.0f, frameState.camDeltaToPrevY(), 1e-6f);
            assertEquals(0.125f, frameState.camDeltaToPrevZ(), 1e-6f);

            // Verify C5 section-local -> camera-relative FP32 exactness:
            // worldX = 1_000_000 + 4.5 = 1_000_004.5 -> relX = 1_000_004.5 - 1_000_000.375 = 4.125
            float[] rel = new float[3];
            frameState.relativizeSectionPoint(
                mgr.originBlockX(secId),
                mgr.originBlockY(secId),
                mgr.originBlockZ(secId),
                4.5f, 2.5f, 4.0f,
                rel
            );
            assertEquals(4.125f, rel[0], 0.0f);
            assertEquals(1.25f, rel[1], 0.0f);
            assertEquals(0.875f, rel[2], 0.0f);

            // SectionTableManager origin stays completely unchanged on camera moves
            frameState.updateCameraPosition(1_000_050.625, 70.0, -999_990.0, camX, camY, camZ);
            assertEquals(1_000_000, mgr.originBlockX(secId));

            // Write 288B FrameUBO off-heap and verify layout values
            long uboPtr = MemoryUtil.nmemCalloc(1, FrameUboLayout.SIZE_BYTES);
            try {
                frameState.writeToFrameUbo(uboPtr);
                assertEquals(1_000_050, FrameUboLayout.readCamBlockX(uboPtr));
                assertEquals(0.625f, FrameUboLayout.readCamFracX(uboPtr), 0.0f);
                assertEquals(50.25f, FrameUboLayout.readCamDeltaToPrevX(uboPtr), 1e-6f);
                assertEquals(100, FrameUboLayout.readCurrTick(uboPtr));
                assertEquals(0.5f, FrameUboLayout.readPartialTick(uboPtr), 1e-6f);
                assertEquals(1.0f, FrameUboLayout.readDrsScale(uboPtr), 1e-6f);
                assertEquals(1, FrameUboLayout.readFrameIndex(uboPtr));
            } finally {
                MemoryUtil.nmemFree(uboPtr);
            }
        }
    }
}
