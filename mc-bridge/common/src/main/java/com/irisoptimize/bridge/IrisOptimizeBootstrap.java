package com.irisoptimize.bridge;

import com.irisoptimize.bridge.compat.DistantHorizonsCompat;
import com.irisoptimize.coregl.GlCapabilityLimits;
import com.irisoptimize.coregl.RendererFallbackState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Loader-agnostic bootstrap & M4/M7 state coordinator for 「あいりすおぷてぃまいず！」.
 */
public final class IrisOptimizeBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConstants.MOD_NAME);

    private static final AtomicReference<RendererFallbackState> FALLBACK_STATE =
        new AtomicReference<>(RendererFallbackState.FALLBACK_SODIUM);
    private static volatile DistantHorizonsCompat dhCompat = new DistantHorizonsCompat(id -> false);
    private static volatile boolean initialized;

    private IrisOptimizeBootstrap() {
    }

    public static void init(Predicate<String> modLoadedCheck) {
        Objects.requireNonNull(modLoadedCheck, "modLoadedCheck");
        dhCompat = new DistantHorizonsCompat(modLoadedCheck);
        initialized = true;
        LOGGER.info(
            "Initialized {} (VoxelClipmaps={})",
            IrisOptimizeConstants.MOD_NAME,
            dhCompat.shouldEnableVoxelClipmaps() ? "enabled" : "disabled (Distant Horizons detected)"
        );
    }

    /**
     * Invoked right after GL context creation & {@code GL.createCapabilities()} (M4 step 3).
     * Evaluates mandatory GL 4.6 Core limits and locks state to {@code FALLBACK_SODIUM} if unmet.
     */
    public static RendererFallbackState evaluateCurrentGlContext() {
        GlCapabilityLimits limits = GlCapabilityLimits.queryFromCurrentContext();
        GlCapabilityLimits.ValidationResult result = limits.validate();
        FALLBACK_STATE.set(result.state());
        if (result.passed()) {
            LOGGER.info(
                "{} GL {}.{} capability check PASSED (SSBO bindings={}, compute tex units={}).",
                IrisOptimizeConstants.MOD_NAME,
                limits.glMajor(),
                limits.glMinor(),
                limits.maxShaderStorageBufferBindings(),
                limits.maxComputeTextureImageUnits()
            );
        } else {
            LOGGER.warn(
                "{} falling back to Sodium renderer: {}",
                IrisOptimizeConstants.MOD_NAME,
                String.join("; ", result.failureReasons())
            );
        }
        return result.state();
    }

    public static void forceFallbackSodium(String reason) {
        FALLBACK_STATE.set(RendererFallbackState.FALLBACK_SODIUM);
        LOGGER.warn("{} forced FALLBACK_SODIUM: {}", IrisOptimizeConstants.MOD_NAME, reason);
    }

    public static RendererFallbackState getFallbackState() {
        return FALLBACK_STATE.get();
    }

    public static boolean isActiveGl46() {
        return FALLBACK_STATE.get().isActive();
    }

    public static DistantHorizonsCompat getDistantHorizonsCompat() {
        return dhCompat;
    }

    public static boolean isInitialized() {
        return initialized;
    }
}
