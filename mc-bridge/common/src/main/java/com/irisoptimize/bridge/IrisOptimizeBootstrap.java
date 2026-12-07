package com.irisoptimize.bridge;

import com.irisoptimize.bridge.compat.DistantHorizonsCompat;
import com.irisoptimize.bridge.glfw.GlfwContextNegotiator;
import com.irisoptimize.coregl.GlCapabilityLimits;
import com.irisoptimize.coregl.GlOptionalCapabilities;
import com.irisoptimize.coregl.RendererFallbackState;
import com.irisoptimize.coregl.debug.GlDebugMessenger;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL43C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Loader-agnostic bootstrap & M4/M7 state coordinator for 「あいりすおぷてぃまいず！」.
 */
public final class IrisOptimizeBootstrap {
    public static final String FORCE_FALLBACK_PROPERTY = "irisoptimize.forceFallback";
    public static final String FORCE_FALLBACK_ENV = "IRISOPTIMIZE_FORCE_FALLBACK";
    public static final String GL_DEBUG_PROPERTY = "irisoptimize.glDebug";
    public static final String GL_DEBUG_ENV = "IRISOPTIMIZE_GL_DEBUG";
    public static final String PROFILE_LOG_PROPERTY = "irisoptimize.profileLog";
    public static final String PROFILE_LOG_ENV = "IRISOPTIMIZE_PROFILE_LOG";
    public static final String SPIKE_LOG_PROPERTY = "irisoptimize.spikeLog";
    public static final String SPIKE_LOG_ENV = "IRISOPTIMIZE_SPIKE_LOG";
    public static final String SPIKE_THRESHOLD_MS_PROPERTY = "irisoptimize.spikeThresholdMs";
    public static final String SPIKE_THRESHOLD_MS_ENV = "IRISOPTIMIZE_SPIKE_THRESHOLD_MS";
    public static final double DEFAULT_SPIKE_THRESHOLD_MS = 20.0;
    public static final String GC_LOG_PROPERTY = "irisoptimize.gcLog";
    public static final String GC_LOG_ENV = "IRISOPTIMIZE_GC_LOG";
    public static final String LEAF_SOLIDIFY_DISTANCE_PROPERTY = "irisoptimize.leafSolidifyDistance";
    public static final String LEAF_SOLIDIFY_DISTANCE_ENV = "IRISOPTIMIZE_LEAF_SOLIDIFY_DISTANCE";
    public static final float DEFAULT_LEAF_SOLIDIFY_DISTANCE = 16.0f;
    public static final String STOCHASTIC_ALPHA_PROPERTY = "irisoptimize.stochasticAlpha";
    public static final String STOCHASTIC_ALPHA_ENV = "IRISOPTIMIZE_STOCHASTIC_ALPHA";
    public static final String TEXTURE_ARRAYS_PROPERTY = "irisoptimize.textureArrays";
    public static final String TEXTURE_ARRAYS_ENV = "IRISOPTIMIZE_TEXTURE_ARRAYS";
    public static final String BC7_ALL_RES_PROPERTY = "irisoptimize.bc7AllRes";
    public static final String BC7_ALL_RES_ENV = "IRISOPTIMIZE_BC7_ALL_RES";
    public static final String SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY = "irisoptimize.suppressSodiumOpaqueUpload";
    public static final String SUPPRESS_SODIUM_OPAQUE_UPLOAD_ENV = "IRISOPTIMIZE_SUPPRESS_SODIUM_OPAQUE_UPLOAD";
    public static final String SHADER_CACHE_PROPERTY = "irisoptimize.shaderCache";
    public static final String SHADER_CACHE_ENV = "IRISOPTIMIZE_SHADER_CACHE";
    public static final String SHADER_PACK_PROPERTY = "irisoptimize.shaderPack";
    public static final String SHADER_PACK_ENV = "IRISOPTIMIZE_SHADER_PACK";
    public static final String SHADER_PACKS_DIR_PROPERTY = "irisoptimize.shaderPacksDir";
    public static final String SHADER_PACKS_DIR_ENV = "IRISOPTIMIZE_SHADER_PACKS_DIR";

    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConstants.MOD_NAME);

    private static final AtomicReference<RendererFallbackState> FALLBACK_STATE =
        new AtomicReference<>(RendererFallbackState.FALLBACK_SODIUM);
    private static final AtomicBoolean FALLBACK_LOCKED = new AtomicBoolean(false);
    private static volatile DistantHorizonsCompat dhCompat = new DistantHorizonsCompat(id -> false);
    private static volatile boolean initialized;
    private static volatile GlDebugMessenger activeDebugMessenger;
    private static volatile boolean translucentPassEnabled;
    private static volatile boolean flywheelLoaded;

    private IrisOptimizeBootstrap() {
    }

    public static void init(Predicate<String> modLoadedCheck) {
        Objects.requireNonNull(modLoadedCheck, "modLoadedCheck");
        dhCompat = new DistantHorizonsCompat(modLoadedCheck);
        flywheelLoaded = modLoadedCheck.test("flywheel");
        initialized = true;
        LOGGER.info(
            "Initialized {} (VoxelClipmaps={}, Flywheel={}, profileLog={}, spikeLog={}, spikeThresholdMs={}, glDebug={}, forceFallback={})",
            IrisOptimizeConstants.MOD_NAME,
            dhCompat.shouldEnableVoxelClipmaps() ? "enabled" : "disabled (Distant Horizons detected)",
            flywheelLoaded,
            isProfileLogEnabled(),
            isSpikeLogEnabled(),
            getSpikeThresholdMs(),
            isGlDebugEnabled(),
            isForcedFallbackConfigured()
        );
    }

    public static boolean isFlywheelLoaded() {
        return flywheelLoaded;
    }

    public static boolean isTranslucentPassEnabled() {
        return translucentPassEnabled;
    }

    public static void setTranslucentPassEnabled(boolean enabled) {
        translucentPassEnabled = enabled;
    }

    /**
     * Returns {@code true} when forced fallback is requested via {@code -Dirisoptimize.forceFallback=true}
     * or environment variable {@code IRISOPTIMIZE_FORCE_FALLBACK=1|true}.
     */
    public static boolean isForcedFallbackConfigured() {
        return isForcedFallbackConfigured(
            System.getProperty(FORCE_FALLBACK_PROPERTY, "false"),
            System.getenv(FORCE_FALLBACK_ENV)
        );
    }

    public static boolean isForcedFallbackConfigured(String propertyValue, String envValue) {
        return isFlagConfigured(propertyValue, envValue);
    }

    public static boolean isGlDebugEnabled() {
        return isGlDebugEnabled(
            System.getProperty(GL_DEBUG_PROPERTY, "false"),
            System.getenv(GL_DEBUG_ENV)
        );
    }

    public static boolean isGlDebugEnabled(String propertyValue, String envValue) {
        return isFlagConfigured(propertyValue, envValue);
    }

    public static boolean isProfileLogEnabled() {
        return isProfileLogEnabled(
            System.getProperty(PROFILE_LOG_PROPERTY, "false"),
            System.getenv(PROFILE_LOG_ENV)
        );
    }

    public static boolean isProfileLogEnabled(String propertyValue, String envValue) {
        return isFlagConfigured(propertyValue, envValue);
    }

    public static boolean isSpikeLogEnabled() {
        return isSpikeLogEnabled(
            System.getProperty(SPIKE_LOG_PROPERTY, "false"),
            System.getenv(SPIKE_LOG_ENV),
            isProfileLogEnabled()
        );
    }

    public static boolean isSpikeLogEnabled(String propertyValue, String envValue) {
        return isSpikeLogEnabled(propertyValue, envValue, isProfileLogEnabled());
    }

    public static boolean isSpikeLogEnabled(String propertyValue, String envValue, boolean profileLogEnabled) {
        return profileLogEnabled || isFlagConfigured(propertyValue, envValue);
    }

    public static double getSpikeThresholdMs() {
        return parseSpikeThresholdMs(
            System.getProperty(SPIKE_THRESHOLD_MS_PROPERTY),
            System.getenv(SPIKE_THRESHOLD_MS_ENV)
        );
    }

    public static double parseSpikeThresholdMs(String propertyValue, String envValue) {
        String candidate = (propertyValue != null && !propertyValue.isBlank()) ? propertyValue : envValue;
        if (candidate != null && !candidate.isBlank()) {
            try {
                double parsed = Double.parseDouble(candidate.trim());
                if (Double.isFinite(parsed) && parsed > 0.0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return DEFAULT_SPIKE_THRESHOLD_MS;
    }

    public static float getLeafSolidifyDistance() {
        return parseLeafSolidifyDistance(
            System.getProperty(LEAF_SOLIDIFY_DISTANCE_PROPERTY),
            System.getenv(LEAF_SOLIDIFY_DISTANCE_ENV)
        );
    }

    public static float parseLeafSolidifyDistance(String propertyValue, String envValue) {
        String candidate = (propertyValue != null && !propertyValue.isBlank()) ? propertyValue : envValue;
        if (candidate != null && !candidate.isBlank()) {
            try {
                float parsed = Float.parseFloat(candidate.trim());
                if (Float.isFinite(parsed)) {
                    return Math.max(0.0f, parsed);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return DEFAULT_LEAF_SOLIDIFY_DISTANCE;
    }

    public static boolean isStochasticAlphaEnabled() {
        return isStochasticAlphaEnabled(
            System.getProperty(STOCHASTIC_ALPHA_PROPERTY, "false"),
            System.getenv(STOCHASTIC_ALPHA_ENV)
        );
    }

    public static boolean isStochasticAlphaEnabled(String propertyValue, String envValue) {
        return isFlagConfigured(propertyValue, envValue);
    }

    public static boolean isTextureArraysEnabled() {
        String prop = System.getProperty(TEXTURE_ARRAYS_PROPERTY);
        String env = System.getenv(TEXTURE_ARRAYS_ENV);
        if (prop != null && !prop.isBlank()) {
            return Boolean.parseBoolean(prop);
        }
        if (env != null && !env.isBlank()) {
            return "1".equals(env) || "true".equalsIgnoreCase(env);
        }
        return true;
    }

    public static boolean isBc7AllResEnabled() {
        return isFlagConfigured(
            System.getProperty(BC7_ALL_RES_PROPERTY, "false"),
            System.getenv(BC7_ALL_RES_ENV)
        );
    }

    /**
     * Returns {@code true} when Sodium's redundant {@code SOLID}/{@code CUTOUT} VBO uploads should
     * be suppressed after {@code IrisOptimizeWorldRenderer} captures section payloads (defaults to
     * {@code true}).
     */
    public static boolean isSuppressSodiumOpaqueUploadEnabled() {
        return isSuppressSodiumOpaqueUploadEnabled(
            System.getProperty(SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY),
            System.getenv(SUPPRESS_SODIUM_OPAQUE_UPLOAD_ENV)
        );
    }

    public static boolean isSuppressSodiumOpaqueUploadEnabled(String propertyValue, String envValue) {
        return isDefaultTrueFlagConfigured(propertyValue, envValue);
    }

    /**
     * Returns {@code true} when disk-backed {@code glGetProgramBinary} shader caching is enabled
     * (defaults to {@code true}; disable via {@code -Dirisoptimize.shaderCache=false}).
     */
    public static boolean isShaderCacheEnabled() {
        return isShaderCacheEnabled(
            System.getProperty(SHADER_CACHE_PROPERTY),
            System.getenv(SHADER_CACHE_ENV)
        );
    }

    public static boolean isShaderCacheEnabled(String propertyValue, String envValue) {
        return isDefaultTrueFlagConfigured(propertyValue, envValue);
    }

    public static String getShaderPackName() {
        return parseShaderPackName(
            System.getProperty(SHADER_PACK_PROPERTY),
            System.getenv(SHADER_PACK_ENV)
        );
    }

    public static String parseShaderPackName(String propertyValue, String envValue) {
        String candidate = (propertyValue != null && !propertyValue.isBlank()) ? propertyValue : envValue;
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        String trimmed = candidate.trim();
        String lower = trimmed.toLowerCase();
        if ("default".equals(lower) || "none".equals(lower) || "vanilla".equals(lower)) {
            return null;
        }
        return trimmed;
    }

    public static String getCustomShaderPacksDir() {
        return parseCustomShaderPacksDir(
            System.getProperty(SHADER_PACKS_DIR_PROPERTY),
            System.getenv(SHADER_PACKS_DIR_ENV)
        );
    }

    public static String parseCustomShaderPacksDir(String propertyValue, String envValue) {
        String candidate = (propertyValue != null && !propertyValue.isBlank()) ? propertyValue : envValue;
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        return candidate.trim();
    }

    private static boolean isDefaultTrueFlagConfigured(String propertyValue, String envValue) {
        if (propertyValue != null && !propertyValue.isBlank()) {
            return Boolean.parseBoolean(propertyValue.trim());
        }
        if (envValue != null && !envValue.isBlank()) {
            String trimmed = envValue.trim();
            return "1".equals(trimmed) || "true".equalsIgnoreCase(trimmed);
        }
        return true;
    }

    private static boolean isFlagConfigured(String propertyValue, String envValue) {
        if (Boolean.parseBoolean(propertyValue)) {
            return true;
        }
        return envValue != null && ("1".equals(envValue) || "true".equalsIgnoreCase(envValue));
    }

    public static void configureGlDebugOutput() {
        if (!isActiveGl46()) {
            return;
        }
        if (isGlDebugEnabled()) {
            if (activeDebugMessenger == null) {
                activeDebugMessenger = new GlDebugMessenger(false, true);
                LOGGER.info("{} installed synchronous GL_KHR_debug messenger.", IrisOptimizeConstants.MOD_NAME);
            }
        } else {
            GL11C.glDisable(GL43C.GL_DEBUG_OUTPUT_SYNCHRONOUS);
        }
    }

    /**
     * Invoked right after GL context creation & {@code GL.createCapabilities()} (M4 step 3).
     * Evaluates mandatory GL 4.6 Core limits and locks state to {@code FALLBACK_SODIUM} if unmet,
     * while preserving any previously locked {@code FALLBACK_SODIUM} state.
     */
    public static RendererFallbackState evaluateCurrentGlContext() {
        RendererFallbackState state = evaluateGlLimits(GlCapabilityLimits::queryFromCurrentContext);
        if (state == RendererFallbackState.ACTIVE_GL46) {
            GlOptionalCapabilities optCaps = GlOptionalCapabilities.queryFromCurrentContext();
            LOGGER.info("{} Modern GL 4.6 capabilities: {}", IrisOptimizeConstants.MOD_NAME, optCaps.summary());
        }
        return state;
    }

    public static RendererFallbackState evaluateGlLimits(Supplier<GlCapabilityLimits> limitsSupplier) {
        Objects.requireNonNull(limitsSupplier, "limitsSupplier");
        if (FALLBACK_LOCKED.get()) {
            FALLBACK_STATE.set(RendererFallbackState.FALLBACK_SODIUM);
            LOGGER.info(
                "{} preserving locked FALLBACK_SODIUM state after GL context creation.",
                IrisOptimizeConstants.MOD_NAME
            );
            return RendererFallbackState.FALLBACK_SODIUM;
        }
        if (isForcedFallbackConfigured()) {
            forceFallbackSodium(GlfwContextNegotiator.FORCED_FALLBACK_REASON);
            return RendererFallbackState.FALLBACK_SODIUM;
        }

        GlCapabilityLimits limits = Objects.requireNonNull(limitsSupplier.get(), "limits");
        GlCapabilityLimits.ValidationResult result = limits.validate();
        if (result.passed()) {
            if (FALLBACK_LOCKED.get()) {
                FALLBACK_STATE.set(RendererFallbackState.FALLBACK_SODIUM);
                return RendererFallbackState.FALLBACK_SODIUM;
            }
            FALLBACK_STATE.set(RendererFallbackState.ACTIVE_GL46);
            LOGGER.info(
                "{} GL {}.{} capability check PASSED (SSBO bindings={}, compute tex units={}).",
                IrisOptimizeConstants.MOD_NAME,
                limits.glMajor(),
                limits.glMinor(),
                limits.maxShaderStorageBufferBindings(),
                limits.maxComputeTextureImageUnits()
            );
            return RendererFallbackState.ACTIVE_GL46;
        }

        forceFallbackSodium(String.join("; ", result.failureReasons()));
        return RendererFallbackState.FALLBACK_SODIUM;
    }

    public static void forceFallbackSodium(String reason) {
        FALLBACK_LOCKED.set(true);
        FALLBACK_STATE.set(RendererFallbackState.FALLBACK_SODIUM);
        LOGGER.warn("{} locked FALLBACK_SODIUM: {}", IrisOptimizeConstants.MOD_NAME, reason);
    }

    public static boolean isFallbackLocked() {
        return FALLBACK_LOCKED.get();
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

    /**
     * Resets global bootstrap state for unit tests only.
     */
    public static void resetForTesting() {
        FALLBACK_LOCKED.set(false);
        FALLBACK_STATE.set(RendererFallbackState.FALLBACK_SODIUM);
        dhCompat = new DistantHorizonsCompat(id -> false);
        flywheelLoaded = false;
        initialized = false;
        GlDebugMessenger messenger = activeDebugMessenger;
        activeDebugMessenger = null;
        if (messenger != null) {
            try {
                messenger.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
