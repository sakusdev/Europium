package org.sakus.europium.pipeline;

/**
 * 32-bit Visibility Buffer word codec (SPEC §4.1 + C2).
 *
 * <pre>
 * bits [31..8] : visibleClusterIdx (24-bit, max 16,777,216)
 * bits [7..1]  : localPrimID       (7-bit, 0..127)
 * bit  [0]     : flag              (1-bit: cutout / double-sided / dynamic)
 * </pre>
 */
public final class VBufferWord {
    public static final int MAX_VISIBLE_CLUSTERS = 1 << 24; // 16,777,216
    public static final int MAX_LOCAL_PRIMS = 128;          // 0..127

    private static final int CLUSTER_MASK = 0xFF_FFFF;
    private static final int LOCAL_PRIM_MASK = 0x7F;

    private VBufferWord() {
    }

    public static boolean isValidClusterIndex(int visibleClusterIdx) {
        return visibleClusterIdx >= 0 && visibleClusterIdx < MAX_VISIBLE_CLUSTERS;
    }

    public static int pack(int visibleClusterIdx, int localPrimId, boolean flag) {
        if (!isValidClusterIndex(visibleClusterIdx)) {
            throw new IllegalArgumentException(
                "visibleClusterIdx out of 24-bit range [0, " + MAX_VISIBLE_CLUSTERS + "): " + visibleClusterIdx
            );
        }
        if (localPrimId < 0 || localPrimId >= MAX_LOCAL_PRIMS) {
            throw new IllegalArgumentException(
                "localPrimId out of 7-bit range [0, " + MAX_LOCAL_PRIMS + "): " + localPrimId
            );
        }
        return (visibleClusterIdx << 8) | ((localPrimId & LOCAL_PRIM_MASK) << 1) | (flag ? 1 : 0);
    }

    public static int unpackVisibleClusterIdx(int word) {
        return (word >>> 8) & CLUSTER_MASK;
    }

    public static int unpackLocalPrimId(int word) {
        return (word >>> 1) & LOCAL_PRIM_MASK;
    }

    public static boolean unpackFlag(int word) {
        return (word & 1) != 0;
    }
}
