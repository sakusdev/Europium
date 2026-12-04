package com.irisoptimize.bridge.render;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;

/**
 * Centralized fallback bypass predicates gated strictly on {@link IrisOptimizeBootstrap#isActiveGl46()}.
 *
 * <p>When {@code FALLBACK_SODIUM} is active, every predicate returns {@code false} so all Mixin hooks
 * immediately return without interfering with stock Sodium 0.6.13 meshing or rendering.
 */
public final class RendererFallbackHooks {
    private RendererFallbackHooks() {
    }

    public static boolean shouldInterceptMeshing() {
        return IrisOptimizeBootstrap.isActiveGl46();
    }

    public static boolean shouldCancelSodiumDraw() {
        return IrisOptimizeBootstrap.isActiveGl46();
    }

    public static boolean shouldExecuteMvpRender() {
        return IrisOptimizeBootstrap.isActiveGl46();
    }

    public static boolean shouldSuppressSodiumOpaqueUpload() {
        return shouldCancelSodiumDraw() && IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled();
    }

    public static boolean shouldCaptureTranslucent() {
        return IrisOptimizeBootstrap.isActiveGl46() && IrisOptimizeBootstrap.isTranslucentPassEnabled();
    }

    public static boolean shouldCancelSodiumTranslucent() {
        return IrisOptimizeBootstrap.isActiveGl46() && IrisOptimizeBootstrap.isTranslucentPassEnabled();
    }
}
