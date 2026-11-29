package com.irisoptimize.bridge.render;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.coregl.GlCapabilityLimits;
import com.irisoptimize.coregl.RendererFallbackState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FallbackBypassContractTest {

    @BeforeEach
    void setUp() {
        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        IrisOptimizeBootstrap.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        IrisOptimizeBootstrap.resetForTesting();
    }

    @Test
    void forcedFallbackPropertyDisablesAllRendererHooks() {
        System.setProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        RendererFallbackState state = IrisOptimizeBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);

        assertEquals(RendererFallbackState.FALLBACK_SODIUM, state);
        assertFalse(RendererFallbackHooks.shouldInterceptMeshing());
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldExecuteMvpRender());
    }

    @Test
    void forceFallbackSodiumLocksBypassPermanently() {
        IrisOptimizeBootstrap.forceFallbackSodium("simulated gl failure");

        assertFalse(RendererFallbackHooks.shouldInterceptMeshing());
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldExecuteMvpRender());

        IrisOptimizeBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);
        assertFalse(RendererFallbackHooks.shouldInterceptMeshing());
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldExecuteMvpRender());
    }

    @Test
    void activeGl46EnablesAllRendererHooks() {
        RendererFallbackState state = IrisOptimizeBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);

        assertEquals(RendererFallbackState.ACTIVE_GL46, state);
        assertTrue(RendererFallbackHooks.shouldInterceptMeshing());
        assertTrue(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertTrue(RendererFallbackHooks.shouldExecuteMvpRender());
    }

    private static GlCapabilityLimits passingGl46Limits() {
        return new GlCapabilityLimits(
            4, 6,
            8, 8, 8, 8, 16,
            GlCapabilityLimits.MIN_SSBO_BLOCK_SIZE_BYTES,
            true, true, true, true, true, true
        );
    }
}
