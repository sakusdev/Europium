package org.sakus.europium.bridge.render;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.coregl.GlCapabilityLimits;
import org.sakus.europium.coregl.RendererFallbackState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FallbackBypassContractTest {

    @BeforeEach
    void setUp() {
        System.clearProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SHADER_CACHE_PROPERTY);
        EuropiumBootstrap.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SHADER_CACHE_PROPERTY);
        EuropiumBootstrap.resetForTesting();
    }

    @Test
    void forcedFallbackPropertyDisablesAllRendererHooks() {
        System.setProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        RendererFallbackState state = EuropiumBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);

        assertEquals(RendererFallbackState.FALLBACK_SODIUM, state);
        assertFalse(RendererFallbackHooks.shouldInterceptMeshing());
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldExecuteMvpRender());
    }

    @Test
    void forceFallbackSodiumLocksBypassPermanently() {
        EuropiumBootstrap.forceFallbackSodium("simulated gl failure");

        assertFalse(RendererFallbackHooks.shouldInterceptMeshing());
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldExecuteMvpRender());

        EuropiumBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);
        assertFalse(RendererFallbackHooks.shouldInterceptMeshing());
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldExecuteMvpRender());
    }

    @Test
    void activeGl46EnablesAllRendererHooks() {
        RendererFallbackState state = EuropiumBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);

        assertEquals(RendererFallbackState.ACTIVE_GL46, state);
        assertTrue(RendererFallbackHooks.shouldInterceptMeshing());
        assertTrue(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertTrue(RendererFallbackHooks.shouldExecuteMvpRender());
        assertTrue(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());
    }

    @Test
    void suppressSodiumOpaqueUploadDefaultsTrueSupportsOverridesAndNeverTriggersUnderFallback() {
        assertTrue(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled(null, null));
        assertFalse(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled("false", null));
        assertFalse(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled(null, "0"));
        assertTrue(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled("true", "0"));
        assertTrue(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled(null, "1"));
        assertTrue(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled());

        // Under FALLBACK_SODIUM (forced or locked), suppression MUST NEVER trigger
        System.setProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        EuropiumBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);
        assertFalse(RendererFallbackHooks.shouldCancelSodiumDraw());
        assertFalse(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());

        // Active GL 4.6 enables suppression by default and respects property=false override
        System.clearProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY);
        EuropiumBootstrap.resetForTesting();
        EuropiumBootstrap.evaluateGlLimits(FallbackBypassContractTest::passingGl46Limits);
        assertTrue(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());

        System.setProperty(EuropiumBootstrap.SUPPRESS_SODIUM_OPAQUE_UPLOAD_PROPERTY, "false");
        assertFalse(EuropiumBootstrap.isSuppressSodiumOpaqueUploadEnabled());
        assertFalse(RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload());
    }

    @Test
    void shaderCacheDefaultsTrueAndRespectsPropertyAndEnvOverrides() {
        assertTrue(EuropiumBootstrap.isShaderCacheEnabled(null, null));
        assertTrue(EuropiumBootstrap.isShaderCacheEnabled());
        assertFalse(EuropiumBootstrap.isShaderCacheEnabled("false", null));
        assertFalse(EuropiumBootstrap.isShaderCacheEnabled(null, "0"));
        assertTrue(EuropiumBootstrap.isShaderCacheEnabled("true", "0"));
        assertTrue(EuropiumBootstrap.isShaderCacheEnabled(null, "1"));

        System.setProperty(EuropiumBootstrap.SHADER_CACHE_PROPERTY, "false");
        assertFalse(EuropiumBootstrap.isShaderCacheEnabled());
    }

    @Test
    void shaderPackSelectionTreatsDefaultNoneVanillaAsNullAndPreservesPackNames() {
        assertNull(EuropiumBootstrap.parseShaderPackName(null, null));
        assertNull(EuropiumBootstrap.parseShaderPackName("default", null));
        assertNull(EuropiumBootstrap.parseShaderPackName("NONE", null));
        assertNull(EuropiumBootstrap.parseShaderPackName("  ", "vanilla"));
        assertEquals("makeup-ultra-fast", EuropiumBootstrap.parseShaderPackName("makeup-ultra-fast", null));
        assertEquals("complementary-reimagined", EuropiumBootstrap.parseShaderPackName(null, " complementary-reimagined "));
        assertEquals("/custom/packs", EuropiumBootstrap.parseCustomShaderPacksDir("/custom/packs", null));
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
