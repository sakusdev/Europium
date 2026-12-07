package org.sakus.europium.bridge.routing;

/**
 * Splits unusually dense custom block/mod models out of chunk sections into Layer 2 instanced meshlets
 * (SPEC §4.4 / Phase 4 M5) so 128-primitive chunk clusters stay uniform and compact.
 */
public final class HighPolyModelSeparator {
    public static final int DEFAULT_QUAD_THRESHOLD = 24;

    private HighPolyModelSeparator() {
    }

    public static boolean shouldPromoteToLayer2(int quadCount) {
        return quadCount > DEFAULT_QUAD_THRESHOLD;
    }

    public static boolean shouldPromoteToLayer2(int quadCount, int customThreshold) {
        return quadCount > Math.max(1, customThreshold);
    }
}
