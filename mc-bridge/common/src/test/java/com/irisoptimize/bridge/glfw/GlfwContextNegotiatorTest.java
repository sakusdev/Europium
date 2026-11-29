package com.irisoptimize.bridge.glfw;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.coregl.GlCapabilityLimits;
import com.irisoptimize.coregl.RendererFallbackState;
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
        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.PROFILE_LOG_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SPIKE_LOG_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        IrisOptimizeBootstrap.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.PROFILE_LOG_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SPIKE_LOG_PROPERTY);
        System.clearProperty(IrisOptimizeBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        IrisOptimizeBootstrap.resetForTesting();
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
                IrisOptimizeBootstrap.forceFallbackSodium(reason);
            }
        );

        assertEquals(0xCAFEBABEL, handle);
        assertEquals(0, errorClears.get());
        assertEquals(0, fallbackLocks.get());
        assertFalse(IrisOptimizeBootstrap.isFallbackLocked());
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

        RendererFallbackState postState = IrisOptimizeBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::passingGl46Limits);
        assertEquals(RendererFallbackState.ACTIVE_GL46, postState);
        assertTrue(IrisOptimizeBootstrap.isActiveGl46());
        assertFalse(IrisOptimizeBootstrap.isFallbackLocked());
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
                IrisOptimizeBootstrap.forceFallbackSodium(reason);
            }
        );

        assertEquals(0x12345678L, handle);
        assertEquals(2, createCalls.get());
        assertTrue(IrisOptimizeBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.getFallbackState());
        assertFalse(IrisOptimizeBootstrap.isActiveGl46());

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
        assertFalse(IrisOptimizeBootstrap.isForcedFallbackConfigured("false", null));
        assertFalse(IrisOptimizeBootstrap.isForcedFallbackConfigured("false", "0"));
        assertFalse(IrisOptimizeBootstrap.isForcedFallbackConfigured("false", "false"));
        assertTrue(IrisOptimizeBootstrap.isForcedFallbackConfigured("true", null));
        assertTrue(IrisOptimizeBootstrap.isForcedFallbackConfigured("TRUE", null));
        assertTrue(IrisOptimizeBootstrap.isForcedFallbackConfigured("false", "1"));
        assertTrue(IrisOptimizeBootstrap.isForcedFallbackConfigured("false", "true"));
        assertTrue(IrisOptimizeBootstrap.isForcedFallbackConfigured("false", "TrUe"));

        System.setProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        assertTrue(IrisOptimizeBootstrap.isForcedFallbackConfigured());

        List<String> events = new ArrayList<>();
        List<String> lockReasons = new ArrayList<>();

        long handle = GlfwContextNegotiator.negotiateCreateWindow(
            IrisOptimizeBootstrap.isForcedFallbackConfigured(),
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
                IrisOptimizeBootstrap.forceFallbackSodium(reason);
            }
        );

        assertEquals(0xBEEFL, handle);
        assertEquals(List.of("lockFallback", "createWindow"), events);
        assertEquals(List.of(GlfwContextNegotiator.FORCED_FALLBACK_REASON), lockReasons);
        assertTrue(IrisOptimizeBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.getFallbackState());
        assertFalse(IrisOptimizeBootstrap.isActiveGl46());
    }

    @Test
    void lockedFallbackCannotBeOverriddenBySubsequentEvaluation() {
        GlfwContextNegotiator.negotiateCreateWindow(
            false,
            (hint, value) -> {},
            () -> 0L,
            () -> 0x00010007,
            IrisOptimizeBootstrap::forceFallbackSodium
        );
        assertTrue(IrisOptimizeBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.getFallbackState());

        // Direct evaluateCurrentGlContext must preserve locked FALLBACK_SODIUM without requiring active GLCapabilities
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.evaluateCurrentGlContext());

        // Even if a full GL 4.6 limit check would pass, locked FALLBACK_SODIUM must never flip to ACTIVE_GL46
        AtomicBoolean queriedLimits = new AtomicBoolean(false);
        RendererFallbackState reEvaluated = IrisOptimizeBootstrap.evaluateGlLimits(() -> {
            queriedLimits.set(true);
            return passingGl46Limits();
        });
        assertFalse(queriedLimits.get());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, reEvaluated);
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.getFallbackState());
        assertFalse(IrisOptimizeBootstrap.isActiveGl46());

        // Also verify forced fallback on NeoForge ImmediateWindowHandler path (direct evaluateCurrentGlContext)
        IrisOptimizeBootstrap.resetForTesting();
        System.setProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY, "true");
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.evaluateCurrentGlContext());
        assertTrue(IrisOptimizeBootstrap.isFallbackLocked());

        System.clearProperty(IrisOptimizeBootstrap.FORCE_FALLBACK_PROPERTY);
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::passingGl46Limits));
        assertFalse(IrisOptimizeBootstrap.isActiveGl46());

        // Also verify failed capability evaluation locks FALLBACK_SODIUM permanently
        IrisOptimizeBootstrap.resetForTesting();
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::failingGl32Limits));
        assertTrue(IrisOptimizeBootstrap.isFallbackLocked());
        assertEquals(RendererFallbackState.FALLBACK_SODIUM, IrisOptimizeBootstrap.evaluateGlLimits(GlfwContextNegotiatorTest::passingGl46Limits));
        assertFalse(IrisOptimizeBootstrap.isActiveGl46());
    }

    @Test
    void glDebugAndProfileLogFlagsDefaultFalseAndGateDebugContextHint() {
        assertFalse(IrisOptimizeBootstrap.isGlDebugEnabled("false", null));
        assertFalse(IrisOptimizeBootstrap.isGlDebugEnabled(null, "0"));
        assertTrue(IrisOptimizeBootstrap.isGlDebugEnabled("true", null));
        assertTrue(IrisOptimizeBootstrap.isGlDebugEnabled("false", "1"));

        assertFalse(IrisOptimizeBootstrap.isProfileLogEnabled("false", null));
        assertFalse(IrisOptimizeBootstrap.isProfileLogEnabled(null, "false"));
        assertTrue(IrisOptimizeBootstrap.isProfileLogEnabled("true", null));
        assertTrue(IrisOptimizeBootstrap.isProfileLogEnabled("false", "true"));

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
        assertFalse(IrisOptimizeBootstrap.isSpikeLogEnabled());
        assertFalse(IrisOptimizeBootstrap.isSpikeLogEnabled("false", null, false));
        assertFalse(IrisOptimizeBootstrap.isSpikeLogEnabled(null, "0", false));
        assertTrue(IrisOptimizeBootstrap.isSpikeLogEnabled("true", null, false));
        assertTrue(IrisOptimizeBootstrap.isSpikeLogEnabled("false", "1", false));
        assertTrue(IrisOptimizeBootstrap.isSpikeLogEnabled("false", null, true));

        System.setProperty(IrisOptimizeBootstrap.PROFILE_LOG_PROPERTY, "true");
        assertTrue(IrisOptimizeBootstrap.isSpikeLogEnabled());
        System.clearProperty(IrisOptimizeBootstrap.PROFILE_LOG_PROPERTY);

        System.setProperty(IrisOptimizeBootstrap.SPIKE_LOG_PROPERTY, "true");
        assertTrue(IrisOptimizeBootstrap.isSpikeLogEnabled());
        System.clearProperty(IrisOptimizeBootstrap.SPIKE_LOG_PROPERTY);
        assertFalse(IrisOptimizeBootstrap.isSpikeLogEnabled());

        assertEquals(IrisOptimizeBootstrap.DEFAULT_SPIKE_THRESHOLD_MS, IrisOptimizeBootstrap.getSpikeThresholdMs());
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs(null, null));
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs("", " "));
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs("0", null));
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs("-5.0", null));
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs("NaN", null));
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs("Infinity", null));
        assertEquals(20.0, IrisOptimizeBootstrap.parseSpikeThresholdMs("abc", null));
        assertEquals(12.5, IrisOptimizeBootstrap.parseSpikeThresholdMs("12.5", null));
        assertEquals(8.25, IrisOptimizeBootstrap.parseSpikeThresholdMs(null, " 8.25 "));

        System.setProperty(IrisOptimizeBootstrap.SPIKE_THRESHOLD_MS_PROPERTY, "15.5");
        assertEquals(15.5, IrisOptimizeBootstrap.getSpikeThresholdMs());
        System.setProperty(IrisOptimizeBootstrap.SPIKE_THRESHOLD_MS_PROPERTY, "-1");
        assertEquals(20.0, IrisOptimizeBootstrap.getSpikeThresholdMs());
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
