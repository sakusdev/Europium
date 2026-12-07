package org.sakus.europium.pipeline.voxel;

import org.sakus.europium.coregl.layout.VoxelSectionMaskLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoxelMaskManagerTest {
    @Test
    void enforcesSolidSubsetOfApproxAndClearsOnUnload() {
        long solidTmp = MemoryUtil.nmemCalloc(1L, VoxelSectionMaskLayout.SIZE_BYTES);
        long approxTmp = MemoryUtil.nmemCalloc(1L, VoxelSectionMaskLayout.SIZE_BYTES);
        try (VoxelMaskManager mgr = new VoxelMaskManager(16)) {
            VoxelSectionMaskLayout.setVoxel(solidTmp, 3, 7, 11, true);
            VoxelSectionMaskLayout.setVoxel(approxTmp, 5, 2, 1, true);
            // Approx intentionally missing (3,7,11) -> manager must OR solid into approx
            mgr.setSectionMasks(2, solidTmp, approxTmp);

            assertTrue(mgr.verifySubsetInvariant(2));
            assertTrue(VoxelSectionMaskLayout.getVoxel(mgr.solidSectionPtr(2), 3, 7, 11));
            assertTrue(VoxelSectionMaskLayout.getVoxel(mgr.approxSectionPtr(2), 3, 7, 11));
            assertTrue(VoxelSectionMaskLayout.getVoxel(mgr.approxSectionPtr(2), 5, 2, 1));
            assertFalse(VoxelSectionMaskLayout.getVoxel(mgr.solidSectionPtr(2), 5, 2, 1));
            assertTrue(mgr.hasDirtySpans());

            mgr.setVoxel(2, 14, 15, 0, true, false);
            assertTrue(mgr.verifySubsetInvariant(2));
            assertTrue(VoxelSectionMaskLayout.getVoxel(mgr.approxSectionPtr(2), 14, 15, 0));

            mgr.clearSection(2);
            assertEquals(0L, VoxelSectionMaskLayout.readSummaryMask(mgr.solidSectionPtr(2)));
            assertEquals(0L, VoxelSectionMaskLayout.readSummaryMask(mgr.approxSectionPtr(2)));
        } finally {
            MemoryUtil.nmemFree(solidTmp);
            MemoryUtil.nmemFree(approxTmp);
        }
    }
}
