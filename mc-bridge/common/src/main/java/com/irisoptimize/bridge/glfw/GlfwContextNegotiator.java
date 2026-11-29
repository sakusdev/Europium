package com.irisoptimize.bridge.glfw;

import com.irisoptimize.bridge.IrisOptimizeConstants;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * Pure, unit-testable GLFW 4.6 Core context negotiator with 2-stage fallback to 3.2 Core (SPEC M4).
 */
public final class GlfwContextNegotiator {
    public static final String FORCED_FALLBACK_REASON = "Forced via system property / environment variable";

    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConstants.MOD_NAME);

    private GlfwContextNegotiator() {
    }

    @FunctionalInterface
    public interface HintSetter {
        void setHint(int hint, int value);
    }

    @FunctionalInterface
    public interface WindowCreator {
        long createWindow();
    }

    @FunctionalInterface
    public interface ErrorClearer {
        int clearError();
    }

    @FunctionalInterface
    public interface FallbackLocker {
        void lockFallback(String reason);
    }

    /**
     * Negotiates an OpenGL 4.6 Core GLFW window, falling back to OpenGL 3.2 Core and locking
     * {@code FALLBACK_SODIUM} if creation fails or if fallback is forced.
     */
    public static long negotiateCreateWindow(
        boolean forcedFallback,
        HintSetter hintSetter,
        WindowCreator original,
        ErrorClearer errorClearer,
        FallbackLocker fallbackLocker
    ) {
        return negotiateCreateWindow(forcedFallback, false, hintSetter, original, errorClearer, fallbackLocker);
    }

    public static long negotiateCreateWindow(
        boolean forcedFallback,
        boolean debugContext,
        HintSetter hintSetter,
        WindowCreator original,
        ErrorClearer errorClearer,
        FallbackLocker fallbackLocker
    ) {
        Objects.requireNonNull(hintSetter, "hintSetter");
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(errorClearer, "errorClearer");
        Objects.requireNonNull(fallbackLocker, "fallbackLocker");

        if (forcedFallback) {
            fallbackLocker.lockFallback(FORCED_FALLBACK_REASON);
            return original.createWindow();
        }

        applyGlContextHints(hintSetter, 4, 6, debugContext);
        long handle = original.createWindow();
        if (handle == 0L) {
            int errorCode = errorClearer.clearError();
            String hexError = Integer.toHexString(errorCode);
            LOGGER.warn(
                "{} failed to create OpenGL 4.6 Core window (GLFW error=0x{}); reverting hints to 3.2 Core and locking FALLBACK_SODIUM.",
                IrisOptimizeConstants.MOD_NAME,
                hexError
            );
            applyGlContextHints(hintSetter, 3, 2, false);
            fallbackLocker.lockFallback("glfwCreateWindow failed for OpenGL 4.6 Core (GLFW error=0x" + hexError + ")");
            handle = original.createWindow();
        }
        return handle;
    }

    private static void applyGlContextHints(HintSetter hintSetter, int major, int minor, boolean debugContext) {
        hintSetter.setHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, major);
        hintSetter.setHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, minor);
        hintSetter.setHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        hintSetter.setHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        if (debugContext) {
            hintSetter.setHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE);
        }
    }
}
