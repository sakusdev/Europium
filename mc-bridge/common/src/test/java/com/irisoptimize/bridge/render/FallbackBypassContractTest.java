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
        System.clearProperty(IrisOptimizeBootstrap.SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SHADER_CACHE_PROPERTY);
        IrisOptimizeBootstrap.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SHADER_CACHE_PROPERTY);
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
        assertTrue(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());
    }

    @Test
    void suppressSodiumOpaqueUploadDefaultsTrueSupportsOverridesAndNeverTriggersUnderFallback() {
        assertTrue(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled(null, null));
        assertFalse(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled("false", null));
        assertFalse(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled(null, "0"));
        assertTrue(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled("true", "0"));
        assertTrue(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled(null, "1"));
        assertTrue(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled());

        // Under FALLBACK_SODIUM (forced or locked), suppression MUST NEVER trigger
        System.setProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        IrisOptimizeBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());

        // Active GL 4.6 enables suppression by default and respects property=false override
        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        IrisOptimizeBootstrap.resetForTesting();
        IrisOptimizeBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);
        assertTrue(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());

        System.setProperty(IrisOptimizeBootstrap.SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY, "false");
        assertFalse(IrisOptimizeBootstrap.isSuppressSodiumOpaqueUploadEnabled());
        assertFalse(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());
    }

    @Test
    void shaderCacheDefaultsTrueAndRespectsPropertyAndEnvOverrides() {
        assertTrue(IrisOptimizeBootstrap.isShaderCacheEnabled(null, null));
        assertTrue(IrisOptimizeBootstrap.isShaderCacheEnabled());
        assertFalse(IrisOptimizeBootstrap.isShaderCacheEnabled("false", null));
        assertFalse(IrisOptimizeBootstrap.isShaderCacheEnabled(null, "0"));
        assertTrue(IrisOptimizeBootstrap.isShaderCacheEnabled("true", "0"));
        assertTrue(IrisOptimizeBootstrap.isShaderCacheEnabled(null, "1"));

        System.setProperty(IrisOptimizeBootstrap.SHADER_CACHE_PROPERTY, "false");
        assertFalse(IrisOptimizeBootstrap.isShaderCacheEnabled());
    }

    @Test
    void shaderPackSelectionTreatsDefaultNoneVanillaAsNullAndPreservesPackNames() {
        assertNull(IrisOptimizeBootstrap.parseShaderPackName(null, null));
        assertNull(IrisOptimizeBootstrap.parseShaderPackName("default", null));
        assertNull(IrisOptimizeBootstrap.parseShaderPackName("NONE", null));
        assertNull(IrisOptimizeBootstrap.parseShaderPackName("  ", "vanilla"));
        assertEquals("makeup-ultra-fast", IrisOptimizeBootstrap.parseShaderPackName("makeup-ultra-fast", null));
        assertEquals("complementary-reimagined", IrisOptimizeBootstrap.parseShaderPackName(null, " complementary-reimagined "));
        assertEquals("/custom/packs", IrisOptimizeBootstrap.parseCustomShaderPacksDir("/custom/packs", null));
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
