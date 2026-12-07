package org.sakus.europium.bridge.render;

import org.sakus.europium.bridge.EuropiumBootstrap;

/**
 * Centralized fallback bypass predicates gated strictly on {@link EuropiumBootstrap#isActiveGl46()}.
 *
 * <p>When {@code FALLBACK_SODIUM} is active, every predicate returns {@code false} so all Mixin hooks
 * immediately return without interfering with stock Sodium 0.6.13 meshing or rendering.
 */
public final class RendererFallbackHooks {
    private RendererFallbackHooks() {
    }

    public static boolean shouldInterceptMeshing() {
        return EuropiumBootstrap.isActiveGl46();
    }

    public static boolean shouldCancelSodiumDraw() {
        return EuropiumBootstrap.isActiveGl46();
    }

    public static boolean shouldExecuteMvpRender() {
        return EuropiumBootstrap.isActiveGl46();
    }

    public static boolean shouldSuppressSodiumOpaqueUpload() {
        return shouldCancelSodiumDraw() && EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled();
    }

    public static boolean shouldCaptureTranslucent() {
        return EuropiumBootstrap.isActiveGl46() && EuropiumBootstrap.isTranslucentPassEnabled();
    }

    public static boolean shouldCancelSodiumTranslucent() {
        return EuropiumBootstrap.isActiveGl46() && EuropiumBootstrap.isTranslucentPassEnabled();
    }
}
