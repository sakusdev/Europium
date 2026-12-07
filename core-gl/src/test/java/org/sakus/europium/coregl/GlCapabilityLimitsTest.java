package org.sakus.europium.coregl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GlCapabilityLimitsTest {

    @Test
    void passesWhenAllMinimumLimitsAreMet() {
        GlCapabilityLimits limits = new GlCapabilityLimits(
            4, 6,
            8, 8, 8, 8,
            16, 128L * 1024L * 1024L,
            true, true, true, true, true, true
        );
        GlCapabilityLimits.ValidationResult result = limits.validate();
        assertTrue(result.passed());
        assertEquals(RendererFallbackState.ACTIVE_GL46, result.state());
        assertTrue(result.failureReasons().isEmpty());
    }

    @Test
    void fallsBackToSodiumWhenVersionOrLimitsFail() {
        GlCapabilityLimits oldMacGl = new GlCapabilityLimits(
            4, 1,
            8, 8, 8, 8,
            16, 128L * 1024L * 1024L,
            true, true, true, true, true, true
        );
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, oldMacGl.validate().state());

        GlCapabilityLimits lowLimits = new GlCapabilityLimits(
            4, 6,
            7, 8, 8, 8,
            15, 64L * 1024L * 1024L,
            true, true, true, true, true, true
        );
        GlCapabilityLimits.ValidationResult result = lowLimits.validate();
        assertFalse(result.passed());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, result.state());
        assertEquals(3, result.failureReasons().size());
    }
}
