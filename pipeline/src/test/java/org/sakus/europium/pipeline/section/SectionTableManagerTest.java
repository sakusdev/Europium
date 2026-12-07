package org.sakus.europium.pipeline.section;

import org.sakus.europium.coregl.layout.FrameUboLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    @Test
    void tryUpdateFromMatricesRejectsZeroFovWithoutCorruptingPriorValidState() {
        CameraRelativeFrameState state = new CameraRelativeFrameState();
        float[] view1 = new float[16];
        CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view1);
        float[] proj70 = new float[16];
        CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
            (float) Math.toRadians(70.0),
            854.0f / 480.0f,
            0.05f,
            768.0f,
            proj70
        );

        assertTrue(state.tryUpdateFromMatrices(
            128.25, 70.5, -256.75,
            128.0, 70.5, -257.0,
            view1, view1, proj70
        ));

        float[] savedCurrVp = state.currViewProj().clone();
        float[] savedPrevVp = state.prevViewProj().clone();
        float[] savedInvCurrVp = state.invCurrViewProj().clone();
        int savedBlockX = state.camBlockX();
        int savedBlockY = state.camBlockY();
        int savedBlockZ = state.camBlockZ();
        float savedFracX = state.camFracX();
        float savedFracY = state.camFracY();
        float savedFracZ = state.camFracZ();
        float savedDeltaX = state.camDeltaToPrevX();
        float savedDeltaY = state.camDeltaToPrevY();
        float savedDeltaZ = state.camDeltaToPrevZ();

        // fov=0 produces +Infinity on diagonal -> tryUpdateFromMatrices returns false and leaves prior state untouched
        float[] projZeroFov = new float[16];
        CameraRelativeFrameState.buildVanillaPerspectiveMatrix(0.0f, 854.0f / 480.0f, 0.05f, 768.0f, projZeroFov);
        assertFalse(state.tryUpdateFromMatrices(
            999.5, 100.0, 999.5,
            128.25, 70.5, -256.75,
            view1, view1, projZeroFov
        ));

        assertArrayEquals(savedCurrVp, state.currViewProj());
        assertArrayEquals(savedPrevVp, state.prevViewProj());
        assertArrayEquals(savedInvCurrVp, state.invCurrViewProj());
        assertEquals(savedBlockX, state.camBlockX());
        assertEquals(savedBlockY, state.camBlockY());
        assertEquals(savedBlockZ, state.camBlockZ());
        assertEquals(savedFracX, state.camFracX());
        assertEquals(savedFracY, state.camFracY());
        assertEquals(savedFracZ, state.camFracZ());
        assertEquals(savedDeltaX, state.camDeltaToPrevX());
        assertEquals(savedDeltaY, state.camDeltaToPrevY());
        assertEquals(savedDeltaZ, state.camDeltaToPrevZ());

        assertThrows(IllegalStateException.class, () -> state.updateFromMatrices(
            999.5, 100.0, 999.5,
            128.25, 70.5, -256.75,
            view1, view1, projZeroFov
        ));

        // Subsequent valid 70-degree frame succeeds cleanly
        float[] view2 = new float[16];
        CameraRelativeFrameState.buildLookDirectionViewMatrix(0.2f, -0.1f, -0.97f, 0.0f, 1.0f, 0.0f, view2);
        assertTrue(state.tryUpdateFromMatrices(
            130.5, 71.25, -255.0,
            128.25, 70.5, -256.75,
            view2, view1, proj70
        ));
        assertEquals(130, state.camBlockX());
        assertEquals(0.5f, state.camFracX(), 0.0f);
        assertEquals(2.25f, state.camDeltaToPrevX(), 1e-6f);
    }

    @Test
    void supportsMultipleNegativeCoordinateSectionsAcrossOctantsWithoutCollisions() {
        try (SectionTableManager mgr = new SectionTableManager()) {
            int light = SectionInfoLayout.encodeUniformLightEntry(15, 0);
            int[][] coords = {
                {-1, -1, -1},
                {-21, -4, -3},
                {-64, -4, -64},
                {-65, -4, -64},
                {63, 3, -1},
                {-1, 5, 17},
                {-127, 0, -127}
            };
            Set<Integer> ids = new HashSet<>();
            for (int[] c : coords) {
                int id = mgr.loadSection(c[0], c[1], c[2], light);
                assertTrue(id > 0);
                assertTrue(ids.add(id), "Duplicate sectionId for (" + c[0] + "," + c[1] + "," + c[2] + ")");
                assertEquals(c[0] << 4, mgr.originBlockX(id));
                assertEquals(c[1] << 4, mgr.originBlockY(id));
                assertEquals(c[2] << 4, mgr.originBlockZ(id));
            }
            for (int[] c : coords) {
                int lookedUp = mgr.getSectionId(c[0], c[1], c[2]);
                assertTrue(lookedUp > 0);
                assertEquals(c[0] << 4, mgr.originBlockX(lookedUp));
                assertEquals(c[1] << 4, mgr.originBlockY(lookedUp));
                assertEquals(c[2] << 4, mgr.originBlockZ(lookedUp));
            }
            assertEquals(coords.length, mgr.loadedSectionCount());
        }
    }

    @Test
    void invokesEvictionListenerBeforeUnloadOnRingGridWrapCollision() {
        try (SectionTableManager mgr = new SectionTableManager(16, 4, 4, 4)) {
            int light = SectionInfoLayout.encodeUniformLightEntry(15, 0);
            List<Integer> evictedWhileStillLoaded = new ArrayList<>();
            mgr.setEvictionListener(evictedId -> {
                assertTrue(mgr.isSectionLoaded(evictedId), "Listener must run BEFORE unloadSectionById");
                evictedWhileStillLoaded.add(evictedId);
            });

            int firstId = mgr.loadSection(-3, -2, -1, light);
            // Same 4x4x4 ring cell: (-3 + 4 = 1, -2, -1)
            int secondId = mgr.loadSection(1, -2, -1, light);
            assertEquals(List.of(firstId), evictedWhileStillLoaded);
            assertEquals(SectionTableManager.UNLOADED_SECTION_ID, mgr.getSectionId(-3, -2, -1));
            assertEquals(secondId, mgr.getSectionId(1, -2, -1));
            assertEquals(1, mgr.loadedSectionCount());
            assertEquals(secondId, mgr.loadedSectionIdAt(0));
            assertEquals(1, mgr.sectionCoordX(secondId));
            assertEquals(-2, mgr.sectionCoordY(secondId));
            assertEquals(-1, mgr.sectionCoordZ(secondId));
        }
    }

    @Test
    void denseLoadedSectionListMaintainsConsistencyThroughLoadAndUnload() {
        try (SectionTableManager mgr = new SectionTableManager()) {
            int light = SectionInfoLayout.encodeUniformLightEntry(15, 0);
            int s1 = mgr.loadSection(1, 2, 3, light);
            int s2 = mgr.loadSection(-4, 0, 5, light);
            int s3 = mgr.loadSection(7, -1, -2, light);
            assertEquals(3, mgr.loadedSectionCount());

            mgr.unloadSectionById(s1);
            assertEquals(2, mgr.loadedSectionCount());

            Set<Integer> remaining = new HashSet<>();
            for (int i = 0; i < mgr.loadedSectionCount(); i++) {
                int id = mgr.loadedSectionIdAt(i);
                remaining.add(id);
                assertTrue(mgr.isSectionLoaded(id));
            }
            assertEquals(Set.of(s2, s3), remaining);
            assertEquals(-4, mgr.sectionCoordX(s2));
            assertEquals(0, mgr.sectionCoordY(s2));
            assertEquals(5, mgr.sectionCoordZ(s2));
        }
    }

    @Test
    void dynamicallyGrowsMaxSectionsWhenIdPoolIsExhausted() {
        try (SectionTableManager mgr = new SectionTableManager(4, 64, 16, 64)) {
            int light = SectionInfoLayout.encodeUniformLightEntry(15, 0);
            Set<Integer> ids = new HashSet<>();
            for (int i = 0; i < 20; i++) {
                int id = mgr.loadSection(i, 0, -i, light);
                assertTrue(ids.add(id));
                assertEquals(i << 4, mgr.originBlockX(id));
                assertEquals((-i) << 4, mgr.originBlockZ(id));
            }
            assertTrue(mgr.maxSections() >= 20);
            assertEquals(20, mgr.loadedSectionCount());
            assertEquals(20, mgr.dirtyCount());
            assertEquals((long) (mgr.maxSections() + 1) * SectionInfoLayout.SIZE_BYTES, mgr.sectionInfoBufferBytes());
        }
    }
}
