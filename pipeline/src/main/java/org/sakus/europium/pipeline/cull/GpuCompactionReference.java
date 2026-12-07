package org.sakus.europium.pipeline.cull;

import org.sakus.europium.pipeline.VBufferWord;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Pure-Java CPU reference for Phase 2C 2-Pass Hi-Z cluster allocation, Front-to-Back band
 * assignment, C2 32-bit V-Buffer word compaction, and {@code 2^24} overflow protection
 * (SPEC §4.1 + §6 Pass 2a/2b + C2).
 */
public final class GpuCompactionReference {
    public static final int MAX_VISIBLE_CLUSTER_LIMIT = VBufferWord.MAX_VISIBLE_CLUSTERS;
    public static final int NUM_OPAQUE_BANDS = 8;
    public static final int NUM_CUTOUT_BANDS = 4;
    public static final int SLOT_CUTOUT_L1A = 16;
    public static final int SLOT_CUTOUT_L1B = 20;
    public static final int NUM_INDIRECT_SLOTS = 24;

    public record ClusterCandidate(
        int clusterIdx,
        int layerId,
        int primCount,
        boolean cutout,
        float distance,
        boolean survivesPass2a,
        boolean disoccludedInPass2b
    ) {
        public ClusterCandidate {
            if (clusterIdx < 0) {
                throw new IllegalArgumentException("clusterIdx must be >= 0: " + clusterIdx);
            }
            if (primCount <= 0 || primCount > VBufferWord.MAX_LOCAL_PRIMS) {
                throw new IllegalArgumentException(
                    "primCount must be in [1, " + VBufferWord.MAX_LOCAL_PRIMS + "]: " + primCount
                );
            }
            if (!Float.isFinite(distance) || distance < 0.0f) {
                throw new IllegalArgumentException("distance must be finite and >= 0: " + distance);
            }
        }
    }

    public record IndirectCommand(
        int slot,
        int countVertices,
        int firstVertex,
        int instanceCount,
        int baseInstance
    ) {
        public int primCount() {
            return countVertices / 6;
        }

        public int firstPrim() {
            return firstVertex / 6;
        }
    }

    public record SimulationResult(
        int[] visibleClusterMeta,
        int pass2aVisCount,
        int pass2bVisCount,
        int overflowCount,
        int[] compactedPrims,
        List<IndirectCommand> pass2aOpaqueCmds,
        List<IndirectCommand> pass2aCutoutCmds,
        List<IndirectCommand> pass2bOpaqueCmds,
        List<IndirectCommand> pass2bCutoutCmds
    ) {
        public int totalVisCount() {
            return pass2aVisCount + pass2bVisCount;
        }
    }

    private GpuCompactionReference() {
    }

    /**
     * Matches GLSL {@code computeFrontToBackBand(float dist)} in {@code cull_common.glsl}.
     */
    public static int computeFrontToBackBand(float dist) {
        double clampedDist = Math.max(dist, 2.0f);
        int band = (int) Math.floor(Math.log(clampedDist) / Math.log(2.0)) - 1;
        return Math.max(0, Math.min(NUM_OPAQUE_BANDS - 1, band));
    }

    /**
     * Matches GLSL {@code computeIndirectSlot(uint layerID, uint isCutout, float dist)}.
     */
    public static int computeIndirectSlot(int layerId, boolean cutout, float dist) {
        int band = computeFrontToBackBand(dist);
        if (cutout) {
            int cutBand = band >>> 1;
            return (layerId == 0) ? (SLOT_CUTOUT_L1A + cutBand) : (SLOT_CUTOUT_L1B + cutBand);
        }
        return (layerId == 0) ? band : (NUM_OPAQUE_BANDS + band);
    }

    public static int effectiveMaxVisibleClusters(int configuredMax) {
        return Math.min(Math.max(0, configuredMax), MAX_VISIBLE_CLUSTER_LIMIT);
    }

    public static int packVBufferWord(int visibleClusterIdx, int localPrimId, boolean cutoutFlag) {
        return VBufferWord.pack(visibleClusterIdx, localPrimId, cutoutFlag);
    }

    public static int[] packClusterWords(int visibleClusterIdx, int primCount, boolean cutoutFlag) {
        if (primCount <= 0 || primCount > VBufferWord.MAX_LOCAL_PRIMS) {
            throw new IllegalArgumentException("primCount out of range [1, 128]: " + primCount);
        }
        int[] words = new int[primCount];
        for (int p = 0; p < primCount; p++) {
            words[p] = packVBufferWord(visibleClusterIdx, p, cutoutFlag);
        }
        return words;
    }

    /**
     * Simulates Pass 2a + Pass 2b culling and C2 compaction identically to the GPU compute pipeline.
     */
    public static SimulationResult simulateTwoPass(
        List<ClusterCandidate> candidates,
        int maxVisibleClusters,
        int compactedPrimCapacity
    ) {
        Objects.requireNonNull(candidates, "candidates");
        int maxVis = effectiveMaxVisibleClusters(maxVisibleClusters);
        int capPrims = Math.max(0, compactedPrimCapacity);

        int totalVis = 0;
        int overflow = 0;

        List<Integer> visMetaList = new ArrayList<>();
        record WorkItem(int visIdx, int slot, ClusterCandidate candidate) {
        }
        List<WorkItem> pass2aItems = new ArrayList<>();
        List<WorkItem> pass2bItems = new ArrayList<>();
        int[] pass2aSlotTotals = new int[NUM_INDIRECT_SLOTS];
        int[] pass2bSlotTotals = new int[NUM_INDIRECT_SLOTS];

        // Pass 2a: visible -> [0, N1)
        for (ClusterCandidate cand : candidates) {
            if (!cand.survivesPass2a()) {
                continue;
            }
            if (totalVis >= maxVis) {
                overflow++;
                continue;
            }
            int visIdx = totalVis++;
            visMetaList.add(cand.clusterIdx());
            int slot = computeIndirectSlot(cand.layerId(), cand.cutout(), cand.distance());
            pass2aSlotTotals[slot] += cand.primCount();
            pass2aItems.add(new WorkItem(visIdx, slot, cand));
        }
        int pass2aVisCount = totalVis;

        // Pass 2b: disoccluded candidates -> [N1, N1 + N2), sharing the exact same totalVis & 2^24 guard
        for (ClusterCandidate cand : candidates) {
            if (cand.survivesPass2a() || !cand.disoccludedInPass2b()) {
                continue;
            }
            if (totalVis >= maxVis) {
                overflow++;
                continue;
            }
            int visIdx = totalVis++;
            visMetaList.add(cand.clusterIdx());
            int slot = computeIndirectSlot(cand.layerId(), cand.cutout(), cand.distance());
            pass2bSlotTotals[slot] += cand.primCount();
            pass2bItems.add(new WorkItem(visIdx, slot, cand));
        }
        int pass2bVisCount = totalVis - pass2aVisCount;

        int[] compactedScratch = new int[capPrims];
        int[] pass2aStarts = new int[NUM_INDIRECT_SLOTS];
        int[] pass2aEnds = new int[NUM_INDIRECT_SLOTS];
        int[] pass2aCounts = new int[NUM_INDIRECT_SLOTS];
        int cursor = 0;
        for (int s = 0; s < NUM_INDIRECT_SLOTS; s++) {
            pass2aStarts[s] = Math.min(cursor, capPrims);
            pass2aEnds[s] = Math.min(pass2aStarts[s] + pass2aSlotTotals[s], capPrims);
            cursor = pass2aEnds[s];
        }
        int pass2aTotalPrims = cursor;
        for (WorkItem item : pass2aItems) {
            int s = item.slot();
            int base = pass2aStarts[s] + pass2aCounts[s];
            int writable = Math.max(0, Math.min(item.candidate().primCount(), pass2aEnds[s] - base));
            for (int p = 0; p < writable; p++) {
                compactedScratch[base + p] = packVBufferWord(item.visIdx(), p, item.candidate().cutout());
            }
            pass2aCounts[s] += writable;
        }

        int[] pass2bStarts = new int[NUM_INDIRECT_SLOTS];
        int[] pass2bEnds = new int[NUM_INDIRECT_SLOTS];
        int[] pass2bCounts = new int[NUM_INDIRECT_SLOTS];
        cursor = pass2aTotalPrims;
        for (int s = 0; s < NUM_INDIRECT_SLOTS; s++) {
            pass2bStarts[s] = Math.min(cursor, capPrims);
            pass2bEnds[s] = Math.min(pass2bStarts[s] + pass2bSlotTotals[s], capPrims);
            cursor = pass2bEnds[s];
        }
        int totalCompactedPrims = cursor;
        for (WorkItem item : pass2bItems) {
            int s = item.slot();
            int base = pass2bStarts[s] + pass2bCounts[s];
            int writable = Math.max(0, Math.min(item.candidate().primCount(), pass2bEnds[s] - base));
            for (int p = 0; p < writable; p++) {
                compactedScratch[base + p] = packVBufferWord(item.visIdx(), p, item.candidate().cutout());
            }
            pass2bCounts[s] += writable;
        }

        List<IndirectCommand> p2aOpaque = collectOpaqueFrontToBack(pass2aStarts, pass2aCounts);
        List<IndirectCommand> p2aCutout = collectCutoutCommands(pass2aStarts, pass2aCounts);
        List<IndirectCommand> p2bOpaque = collectOpaqueFrontToBack(pass2bStarts, pass2bCounts);
        List<IndirectCommand> p2bCutout = collectCutoutCommands(pass2bStarts, pass2bCounts);

        int[] visMeta = new int[visMetaList.size()];
        for (int i = 0; i < visMeta.length; i++) {
            visMeta[i] = visMetaList.get(i);
        }

        return new SimulationResult(
            visMeta,
            pass2aVisCount,
            pass2bVisCount,
            overflow,
            Arrays.copyOf(compactedScratch, totalCompactedPrims),
            p2aOpaque,
            p2aCutout,
            p2bOpaque,
            p2bCutout
        );
    }

    private static List<IndirectCommand> collectOpaqueFrontToBack(int[] starts, int[] counts) {
        List<IndirectCommand> cmds = new ArrayList<>();
        for (int band = 0; band < NUM_OPAQUE_BANDS; band++) {
            if (counts[band] > 0) {
                cmds.add(new IndirectCommand(band, counts[band] * 6, starts[band] * 6, 1, 0));
            }
            int s1b = NUM_OPAQUE_BANDS + band;
            if (counts[s1b] > 0) {
                cmds.add(new IndirectCommand(s1b, counts[s1b] * 6, starts[s1b] * 6, 1, 0));
            }
        }
        return List.copyOf(cmds);
    }

    private static List<IndirectCommand> collectCutoutCommands(int[] starts, int[] counts) {
        List<IndirectCommand> cmds = new ArrayList<>();
        for (int s = SLOT_CUTOUT_L1A; s < NUM_INDIRECT_SLOTS; s++) {
            if (counts[s] > 0) {
                cmds.add(new IndirectCommand(s, counts[s] * 6, starts[s] * 6, 1, 0));
            }
        }
        return List.copyOf(cmds);
    }
}
