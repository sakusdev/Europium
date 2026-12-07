package org.sakus.europium.pipeline.cull;

import org.sakus.europium.pipeline.VBufferWord;
import org.sakus.europium.pipeline.cull.GpuCompactionReference.ClusterCandidate;
import org.sakus.europium.pipeline.cull.GpuCompactionReference.IndirectCommand;
import org.sakus.europium.pipeline.cull.GpuCompactionReference.SimulationResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CompactionReferenceTest {

    @Test
    void packsVBufferWordsWithExactC2BitLayout() {
        int visCluster = 0xAB_CDEF;
        int localPrim = 99;
        int wordCutout = GpuCompactionReference.packVBufferWord(visCluster, localPrim, true);
        assertEquals(visCluster, VBufferWord.unpackVisibleClusterIdx(wordCutout));
        assertEquals(localPrim, VBufferWord.unpackLocalPrimId(wordCutout));
        assertTrue(VBufferWord.unpackFlag(wordCutout));
        assertEquals((visCluster << 8) | (localPrim << 1) | 1, wordCutout);

        int[] clusterWords = GpuCompactionReference.packClusterWords(42, 5, false);
        assertEquals(5, clusterWords.length);
        for (int p = 0; p < 5; p++) {
            assertEquals(42, VBufferWord.unpackVisibleClusterIdx(clusterWords[p]));
            assertEquals(p, VBufferWord.unpackLocalPrimId(clusterWords[p]));
            assertFalse(VBufferWord.unpackFlag(clusterWords[p]));
        }
    }

    @Test
    void assignsFrontToBackLogBandsAndMaintainsPass2aPass2bIdUniqueness() {
        assertEquals(0, GpuCompactionReference.computeFrontToBackBand(0.5f));
        assertEquals(0, GpuCompactionReference.computeFrontToBackBand(3.9f));
        assertEquals(1, GpuCompactionReference.computeFrontToBackBand(4.0f));
        assertEquals(2, GpuCompactionReference.computeFrontToBackBand(12.0f));
        assertEquals(3, GpuCompactionReference.computeFrontToBackBand(24.0f));
        assertEquals(4, GpuCompactionReference.computeFrontToBackBand(48.0f));
        assertEquals(5, GpuCompactionReference.computeFrontToBackBand(96.0f));
        assertEquals(6, GpuCompactionReference.computeFrontToBackBand(192.0f));
        assertEquals(7, GpuCompactionReference.computeFrontToBackBand(500.0f));

        // Band 6 -> 192m -> cutBand 3 -> 16+3=19, 20+3=23; Band 2 (10m) -> cutBand 1 -> 17, 21
        assertEquals(17, GpuCompactionReference.computeIndirectSlot(0, true, 10.0f));
        assertEquals(21, GpuCompactionReference.computeIndirectSlot(1, true, 10.0f));
        assertEquals(16, GpuCompactionReference.computeIndirectSlot(0, true, 2.0f));
        assertEquals(20, GpuCompactionReference.computeIndirectSlot(1, true, 2.0f));
        assertEquals(19, GpuCompactionReference.computeIndirectSlot(0, true, 200.0f));
        assertEquals(23, GpuCompactionReference.computeIndirectSlot(1, true, 200.0f));
        assertEquals(3, GpuCompactionReference.computeIndirectSlot(0, false, 24.0f));
        assertEquals(11, GpuCompactionReference.computeIndirectSlot(1, false, 24.0f));

        List<ClusterCandidate> candidates = List.of(
            new ClusterCandidate(10, 0, 4, false, 150.0f, true, false),  // Pass2a L1a band 6
            new ClusterCandidate(11, 1, 2, false, 3.0f, true, false),    // Pass2a L1b band 0
            new ClusterCandidate(12, 0, 3, false, 5.0f, true, false),    // Pass2a L1a band 1
            new ClusterCandidate(13, 1, 6, true, 12.0f, true, false),    // Pass2a L1b cutout band 1 (slot 21)
            new ClusterCandidate(14, 0, 5, false, 20.0f, false, true),   // Pass2b L1a band 3
            new ClusterCandidate(15, 0, 7, false, 60.0f, false, false),  // Fully occluded -> dropped
            new ClusterCandidate(16, 1, 2, true, 8.0f, false, true)      // Pass2b L1b cutout band 1 (slot 21)
        );

        SimulationResult sim = GpuCompactionReference.simulateTwoPass(candidates, 1024, 1024);
        assertEquals(4, sim.pass2aVisCount());
        assertEquals(2, sim.pass2bVisCount());
        assertEquals(6, sim.totalVisCount());
        assertEquals(0, sim.overflowCount());
        assertArrayEquals(new int[]{10, 11, 12, 13, 14, 16}, sim.visibleClusterMeta());

        // Verify unique visibleClusterIdx values across [0, N1) + [N1, N1 + N2)
        Set<Integer> seenVisIds = new HashSet<>();
        int totalExpectedPrims = 4 + 2 + 3 + 6 + 5 + 2;
        assertEquals(totalExpectedPrims, sim.compactedPrims().length);
        for (int word : sim.compactedPrims()) {
            int visIdx = VBufferWord.unpackVisibleClusterIdx(word);
            assertTrue(visIdx >= 0 && visIdx < sim.totalVisCount());
            seenVisIds.add(visIdx);
        }
        assertEquals(6, seenVisIds.size());

        // Verify strict Front-to-Back order in Pass 2a opaque commands: band 0 (slot 8) -> band 1 (slot 1) -> band 6 (slot 6)
        assertEquals(3, sim.pass2aOpaqueCmds().size());
        assertEquals(8, sim.pass2aOpaqueCmds().get(0).slot());
        assertEquals(1, sim.pass2aOpaqueCmds().get(1).slot());
        assertEquals(6, sim.pass2aOpaqueCmds().get(2).slot());

        for (IndirectCommand cmd : sim.pass2aOpaqueCmds()) {
            int band = cmd.slot() & 7;
            assertTrue(band >= 0 && band <= 7);
        }
        assertEquals(1, sim.pass2aCutoutCmds().size());
        assertEquals(21, sim.pass2aCutoutCmds().get(0).slot());

        assertEquals(1, sim.pass2bOpaqueCmds().size());
        assertEquals(3, sim.pass2bOpaqueCmds().get(0).slot());
        assertEquals(1, sim.pass2bCutoutCmds().size());
        assertEquals(21, sim.pass2bCutoutCmds().get(0).slot());
    }

    @Test
    void enforces24BitVisibleClusterLimitAndTracksOverflowSafely() {
        assertEquals(1 << 24, GpuCompactionReference.effectiveMaxVisibleClusters(Integer.MAX_VALUE));
        assertEquals(4, GpuCompactionReference.effectiveMaxVisibleClusters(4));

        List<ClusterCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            candidates.add(new ClusterCandidate(100 + i, 0, 2, false, 10.0f, i < 4, i >= 4));
        }

        // Cap at 4 total visible clusters across Pass 2a + Pass 2b
        SimulationResult sim = GpuCompactionReference.simulateTwoPass(candidates, 4, 256);
        assertEquals(4, sim.pass2aVisCount());
        assertEquals(0, sim.pass2bVisCount());
        assertEquals(2, sim.overflowCount());
        assertEquals(8, sim.compactedPrims().length);

        for (int word : sim.compactedPrims()) {
            int visIdx = VBufferWord.unpackVisibleClusterIdx(word);
            assertTrue(VBufferWord.isValidClusterIndex(visIdx));
            assertTrue(visIdx < 4);
        }
    }
}
