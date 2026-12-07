package org.sakus.europium.bridge.glfw;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.coregl.GlCapabilityLimits;
import org.sakus.europium.coregl.RendererFallbackState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GlfwContextNegotiatorTest {

    @BeforeEach
    void setUp() {
        System.clearProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(EuropiumBootstrap.PROFILE_LOG_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SPIKE_LOG_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        EuropiumBootstrap.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(EuropiumBootstrap.PROFILE_LOG_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SPIKE_LOG_PROPERTY);
        System.clearProperty(EuropiumBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        EuropiumBootstrap.resetForTesting();
    }

    @Test
    void gl46CoreSucceedsOnFirstCall() {
        List<String> events = new ArrayList<>();
        AtomicInteger errorClears = new AtomicInteger();
        AtomicInteger fallbackLocks = new AtomicInteger();

        long handle = GlfwContextNegotiator.negotiateCreateWindow(
            false,
            (hint, value) -> events.add("hint:" + hint + "=" + value),
            () -> {
                events.add("createWindow");
                return 0xCAFEBABEL;
            },
            () -> {
                errorClears.incrementAndGet();
                return 0;
            },
            reason -> {
                fallbackLocks.incrementAndGet();
                EuropiumBootstrap.forceFallbackSodium(reason);
            }
        );

        assertEquals(0xCAFEBABEL, handle);
        assertEquals(0, errorClears.get());
        assertEquals(0, fallbackLocks.get());
        assertFalse(EuropiumBootstrap.isFallbackLocked());
        assertEquals(
            List.of(
                "hint:" + GLFW.GLFW_CONTEXT_VERSION_MAJOR + "=4",
                "hint:" + GLFW.GLFW_CONTEXT_VERSION_MINOR + "=6",
                "hint:" + GLFW.GLFW_OPENGL_PROFILE + "=" + GLFW.GLFW_OPENGL_CORE_PROFILE,
                "hint:" + GLFW.GLFW_OPENGL_FORWARD_COMPAT + "=" + GLFW.GLFW_TRUE,
                "createWindow"
            ),
            events
        );

        RendererFallbackState postState = EuropiumBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::passingGl46Limits);
        assertEquals(RendererFallbackState.ACTIVE_GL46, postState);
        assertTrue(EuropiumBootstrap.isActiveGl46());
        assertFalse(EuropiumBootstrap.isFallbackLocked());
    }

    @Test
    void gl46FailureClearsErrorRevertsTo32CoreLocksFallbackAndRetries() {
        List<String> events = new ArrayList<>();
        AtomicInteger createCalls = new AtomicInteger();

        long handle = GlfwContextNegotiator.negotiateCreateWindow(
            false,
            (hint, value) -> events.add("hint:" + hint + "=" + value),
            () -> {
                int call = createCalls.incrementAndGet();
                events.add("createWindow#" + call);
                return call == 1 ? 0L : 0x12345678L;
            },
            () -> {
                events.add("clearError");
                return 0x00010007;
            },
            reason -> {
                events.add("lockFallback");
                EuropiumBootstrap.forceFallbackSodium(reason);
            }
        );

        assertEquals(0x12345678L, handle);
        assertEquals(2, createCalls.get());
        assertTrue(EuropiumBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.getFallbackState());
        assertFalse(EuropiumBootstrap.isActiveGl46());

        assertEquals(
            List.of(
                "hint:" + GLFW.GLFW_CONTEXT_VERSION_MAJOR + "=4",
                "hint:" + GLFW.GLFW_CONTEXT_VERSION_MINOR + "=6",
                "hint:" + GLFW.GLFW_OPENGL_PROFILE + "=" + GLFW.GLFW_OPENGL_CORE_PROFILE,
                "hint:" + GLFW.GLFW_OPENGL_FORWARD_COMPAT + "=" + GLFW.GLFW_TRUE,
                "createWindow#1",
                "clearError",
                "hint:" + GLFW.GLFW_CONTEXT_VERSION_MAJOR + "=3",
                "hint:" + GLFW.GLFW_CONTEXT_VERSION_MINOR + "=2",
                "hint:" + GLFW.GLFW_OPENGL_PROFILE + "=" + GLFW.GLFW_OPENGL_CORE_PROFILE,
                "hint:" + GLFW.GLFW_OPENGL_FORWARD_COMPAT + "=" + GLFW.GLFW_TRUE,
                "lockFallback",
                "createWindow#2"
            ),
            events
        );
    }

    @Test
    void forcedFallbackSkips46HintsAndLocksFallbackSodium() {
        assertFalse(EuropiumBootstrap.isForcedFallbackConfigured("false", null));
        assertFalse(EuropiumBootstrap.isForcedFallbackConfigured("false", "0"));
        assertFalse(EuropiumBootstrap.isForcedFallbackConfigured("false", "false"));
        assertTrue(EuropiumBootstrap.isForcedFallbackConfigured("true", null));
        assertTrue(EuropiumBootstrap.isForcedFallbackConfigured("TRUE", null));
        assertTrue(EuropiumBootstrap.isForcedFallbackConfigured("false", "1"));
        assertTrue(EuropiumBootstrap.isForcedFallbackConfigured("false", "true"));
        assertTrue(EuropiumBootstrap.isForcedFallbackConfigured("false", "TrUe"));

        System.setProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        assertTrue(EuropiumBootstrap.isForcedFallbackConfigured());

        List<String> events = new ArrayList<>();
        List<String> lockReasons = new ArrayList<>();

        long handle = GlfwContextNegotiator.negotiateCreateWindow(
            EuropiumBootstrap.isForcedFallbackConfigured(),
            (hint, value) -> events.add("hint:" + hint + "=" + value),
            () -> {
                events.add("createWindow");
                return 0xBEEFL;
            },
            () -> {
                events.add("clearError");
                return 0;
            },
            reason -> {
                events.add("lockFallback");
                lockReasons.add(reason);
                EuropiumBootstrap.forceFallbackSodium(reason);
            }
        );

        assertEquals(0xBEEFL, handle);
        assertEquals(List.of("lockFallback", "createWindow"), events);
        assertEquals(List.of(GlfwContextNegotiator.FORCED_FALLBACK_REASON), lockReasons);
        assertTrue(EuropiumBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.getFallbackState());
        assertFalse(EuropiumBootstrap.isActiveGl46());
    }

    @Test
    void lockedFallbackCannotBeOverriddenBySubsequentEvaluation() {
        GlfwContextNegotiator.negotiateCreateWindow(
            false,
            (hint, value) -> {},
            () -> 0L,
            () -> 0x00010007,
            EuropiumBootstrap::forceFallbackSodium
        );
        assertTrue(EuropiumBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.getFallbackState());

        // Direct evaluateCurrentGlContext must preserve locked FALLBACK_SODIUM without requiring active GLCapabilities
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.evaluateCurrentGlContext());

        // Even if a full GL 4.6 limit check would pass, locked FALLBACK_SODIUM must never flip to ACTIVE_GL46
        AtomicBoolean queriedLimits = new AtomicBoolean(false);
        RendererFallbackState reEvaluated = EuropiumBootstrap.evaluateGlLimits(() -> {
            queriedLimits.set(true);
            return passingGl46Limits();
        });
        assertFalse(queriedLimits.get());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, reEvaluated);
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.getFallbackState());
        assertFalse(EuropiumBootstrap.isActiveGl46());

        // Also verify forced fallback on NeoForge ImmediateWindowHandler path (direct evaluateCurrentGlContext)
        EuropiumBootstrap.resetForTesting();
        System.setProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.evaluateCurrentGlContext());
        assertTrue(EuropiumBootstrap.isFallbackLocked());

        System.clearProperty(EuropiumBootstrap.FORCE_FALLBACK_PROPERTY);
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::passingGl46Limits));
        assertFalse(EuropiumBootstrap.isActiveGl46());

        // Also verify failed capability evaluation locks FALLBACK_SODIUM permanently
        EuropiumBootstrap.resetForTesting();
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::failingGl32Limits));
        assertTrue(EuropiumBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, EuropiumBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::passingGl46Limits));
        assertFalse(EuropiumBootstrap.isActiveGl46());
    }

    @Test
    void glDebugAndProfileLogFlagsDefaultFalseAndGateDebugContextHint() {
        assertFalse(EuropiumBootstrap.isGlDebugEnabled("false", null));
        assertFalse(EuropiumBootstrap.isGlDebugEnabled(null, "0"));
        assertTrue(EuropiumBootstrap.isGlDebugEnabled("true", null));
        assertTrue(EuropiumBootstrap.isGlDebugEnabled("false", "1"));

        assertFalse(EuropiumBootstrap.isProfileLogEnabled("false", null));
        assertFalse(EuropiumBootstrap.isProfileLogEnabled(null, "false"));
        assertTrue(EuropiumBootstrap.isProfileLogEnabled("true", null));
        assertTrue(EuropiumBootstrap.isProfileLogEnabled("false", "true"));

        List<String> noDebugHints = new ArrayList<>();
        GlfwContextNegotiator.negotiateCreateWindow(
            false,
            false,
            (hint, value) -> noDebugHints.add(hint + "=" + value),
            () -> 1L,
            () -> 0,
            r -> {}
        );
        assertFalse(noDebugHints.contains(GLFW.GLFW_OPENGL_DEBUG_CONTEXT + "=" + GLFW.GLFW_TRUE));

        List<String> debugHints = new ArrayList<>();
        GlfwContextNegotiator.negotiateCreateWindow(
            false,
            true,
            (hint, value) -> debugHints.add(hint + "=" + value),
            () -> 1L,
            () -> 0,
            r -> {}
        );
        assertTrue(debugHints.contains(GLFW.GLFW_OPENGL_DEBUG_CONTEXT + "=" + GLFW.GLFW_TRUE));
    }

    @Test
    void spikeLogAndThresholdDefaultsAndOverrides() {
        assertFalse(EuropiumBootstrap.isSpikeLogEnabled());
        assertFalse(EuropiumBootstrap.isSpikeLogEnabled("false", null, false));
        assertFalse(EuropiumBootstrap.isSpikeLogEnabled(null, "0", false));
        assertTrue(EuropiumBootstrap.isSpikeLogEnabled("true", null, false));
        assertTrue(EuropiumBootstrap.isSpikeLogEnabled("false", "1", false));
        assertTrue(EuropiumBootstrap.isSpikeLogEnabled("false", null, true));

        System.setProperty(EuropiumBootstrap.PROFILE_LOG_PROPERTY, "true");
        assertTrue(EuropiumBootstrap.isSpikeLogEnabled());
        System.clearProperty(EuropiumBootstrap.PROFILE_LOG_PROPERTY);

        System.setProperty(EuropiumBootstrap.SPIKE_LOG_PROPERTY, "true");
        assertTrue(EuropiumBootstrap.isSpikeLogEnabled());
        System.clearProperty(EuropiumBootstrap.SPIKE_LOG_PROPERTY);
        assertFalse(EuropiumBootstrap.isSpikeLogEnabled());

        assertEquals(EuropiumBootstrap.DEFAULT_SPIKE_THRESHOLD_MS, EuropiumBootstrap.getSpikeThresholdMs());
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs(null, null));
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs("", " "));
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs("0", null));
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs("-5.0", null));
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs("NaN", null));
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs("Infinity", null));
        assertEquals(20.0, EuropiumBootstrap.parseSpikeThresholdMs("abc", null));
        assertEquals(12.5, EuropiumBootstrap.parseSpikeThresholdMs("12.5", null));
        assertEquals(8.25, EuropiumBootstrap.parseSpikeThresholdMs(null, " 8.25 "));

        System.setProperty(EuropiumBootstrap.SPIKE_THRESHOLD_MS_PROPERTY, "15.5");
        assertEquals(15.5, EuropiumBootstrap.getSpikeThresholdMs());
        System.setProperty(EuropiumBootstrap.SPIKE_THRESHOLD_MS_PROPERTY, "-1");
        assertEquals(20.0, EuropiumBootstrap.getSpikeThresholdMs());
    }

    private static GlCapabilityLimits passingGl46Limits() {
        return new GlCapabilityLimits(
            4, 6,
            8, 8, 8, 8, 16,
            GlCapabilityLimits.MIN_SSBO_BLOCK_SIZE_BYTES,
            true, true, true, true, true, true
        );
    }

    private static GlCapabilityLimits failingGl32Limits() {
        return new GlCapabilityLimits(
            3, 2,
            4, 4, 4, 0, 8,
            16L * 1024L * 1024L,
            false, false, false, false, false, false
        );
    }
}
