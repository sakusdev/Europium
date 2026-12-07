package org.sakus.europium.coregl;

/**
 * Global renderer operating mode determined during GLFW context creation and GL 4.6 capability verification (M4).
 */
public enum RendererFallbackState {
    /**
     * OpenGL 4.6 Core Profile and all required hardware limits / extensions are satisfied.
     */
    ACTIVE_GL46,

    /**
     * Fallback to stock Sodium rendering; all custom GL46 Mixin hooks and pipeline passes must bypass cleanly.
     */
    FALLBACK_SODIUM;

    public boolean isActive() {
        return this == ACTIVE_GL46;
    }

    public boolean isFallback() {
        return this == FALLBACK_SODIUM;
    }
}
