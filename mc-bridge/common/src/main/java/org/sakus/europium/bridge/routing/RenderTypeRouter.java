package org.sakus.europium.bridge.routing;

import org.sakus.europium.pipeline.translucent.TranslucentPassManager;

/**
 * Classifies Sodium / Vanilla render layers and RenderType names into GPU-driven buckets (SPEC §4.5 / M5).
 */
public final class RenderTypeRouter {
    public enum RouteBucket {
        OPAQUE_AXIS_OR_SUBVOXEL,
        CUTOUT_ALPHA_TEST,
        TRANSLUCENT_WATER_SSR,
        TRANSLUCENT_OIT,
        ADDITIVE_SPECIAL,
        LAYER2_BAKED,
        LAYER3_DYNAMIC
    }

    private RenderTypeRouter() {
    }

    public static RouteBucket classifyByName(String renderTypeName, boolean isWaterOrFluid, boolean isHighPolyBaked) {
        if (isHighPolyBaked) {
            return RouteBucket.LAYER2_BAKED;
        }
        if (renderTypeName == null || renderTypeName.isEmpty()) {
            return isWaterOrFluid ? RouteBucket.TRANSLUCENT_WATER_SSR : RouteBucket.OPAQUE_AXIS_OR_SUBVOXEL;
        }
        String lower = renderTypeName.toLowerCase();
        if (isWaterOrFluid || lower.contains("water")) {
            return RouteBucket.TRANSLUCENT_WATER_SSR;
        }
        if (lower.contains("glint")
            || lower.contains("lightning")
            || lower.contains("beacon")
            || lower.contains("end_portal")
            || lower.contains("end_gateway")
            || lower.contains("eyes")) {
            return RouteBucket.ADDITIVE_SPECIAL;
        }
        if (lower.contains("translucent") || lower.contains("tripwire") || lower.contains("stained_glass")) {
            return RouteBucket.TRANSLUCENT_OIT;
        }
        if (lower.contains("cutout")) {
            return RouteBucket.CUTOUT_ALPHA_TEST;
        }
        if (lower.contains("solid")) {
            return RouteBucket.OPAQUE_AXIS_OR_SUBVOXEL;
        }
        return RouteBucket.LAYER3_DYNAMIC;
    }

    public static int toTranslucentPassBucket(RouteBucket bucket) {
        return switch (bucket) {
            case TRANSLUCENT_WATER_SSR -> TranslucentPassManager.BUCKET_WATER_SSR;
            case ADDITIVE_SPECIAL -> TranslucentPassManager.BUCKET_ADDITIVE_SPECIAL;
            default -> TranslucentPassManager.BUCKET_OIT_TRANSLUCENT;
        };
    }
}
