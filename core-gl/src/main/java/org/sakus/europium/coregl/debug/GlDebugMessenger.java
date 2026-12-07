package org.sakus.europium.coregl.debug;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GLDebugMessageCallback;

import java.util.ArrayList;
import java.util.List;

/**
 * Synchronous {@code GL_KHR_debug} strict error messenger (SPEC §9.2).
 *
 * <p>Ignores {@code GL_DEBUG_SEVERITY_NOTIFICATION}, tracks {@code HIGH}/{@code MEDIUM}/{@code LOW} counts,
 * retains recent error messages, and optionally throws immediately on {@code HIGH}/{@code MEDIUM} when {@code failFast = true}.
 */
public final class GlDebugMessenger implements AutoCloseable {
    public static final int DEFAULT_MAX_RECENT_MESSAGES = 64;

    public static final class GlDebugException extends RuntimeException {
        public GlDebugException(String message) {
            super(message);
        }
    }

    private final boolean failFast;
    private final boolean synchronous;
    private final int maxRecentMessages;
    private final List<String> recentMessages = new ArrayList<>();
    private final GLDebugMessageCallback callback;

    private int highCount;
    private int mediumCount;
    private int lowCount;
    private boolean closed;

    public GlDebugMessenger(boolean failFast) {
        this(failFast, true, DEFAULT_MAX_RECENT_MESSAGES);
    }

    public GlDebugMessenger(boolean failFast, int maxRecentMessages) {
        this(failFast, true, maxRecentMessages);
    }

    public GlDebugMessenger(boolean failFast, boolean synchronous) {
        this(failFast, synchronous, DEFAULT_MAX_RECENT_MESSAGES);
    }

    public GlDebugMessenger(boolean failFast, boolean synchronous, int maxRecentMessages) {
        if (maxRecentMessages <= 0) {
            throw new IllegalArgumentException("maxRecentMessages must be > 0");
        }
        this.failFast = failFast;
        this.synchronous = synchronous;
        this.maxRecentMessages = maxRecentMessages;

        GL11C.glEnable(GL43C.GL_DEBUG_OUTPUT);
        if (synchronous) {
            GL11C.glEnable(GL43C.GL_DEBUG_OUTPUT_SYNCHRONOUS);
        } else {
            GL11C.glDisable(GL43C.GL_DEBUG_OUTPUT_SYNCHRONOUS);
        }
        GL43C.glDebugMessageControl(
            GL11C.GL_DONT_CARE,
            GL11C.GL_DONT_CARE,
            GL43C.GL_DEBUG_SEVERITY_NOTIFICATION,
            (int[]) null,
            false
        );

        this.callback = GLDebugMessageCallback.create(this::onMessage);
        GL43C.glDebugMessageCallback(this.callback, 0L);
    }

    public boolean isSynchronous() {
        return synchronous;
    }

    private void onMessage(int source, int type, int id, int severity, int length, long messagePtr, long userParam) {
        if (severity == GL43C.GL_DEBUG_SEVERITY_NOTIFICATION) {
            return;
        }
        String text = GLDebugMessageCallback.getMessage(length, messagePtr);
        String formatted = "[" + severityName(severity) + "][" + sourceName(source) + "]["
            + typeName(type) + "][id=" + id + "] " + text;

        if (severity == GL43C.GL_DEBUG_SEVERITY_HIGH) {
            highCount++;
        } else if (severity == GL43C.GL_DEBUG_SEVERITY_MEDIUM) {
            mediumCount++;
        } else if (severity == GL43C.GL_DEBUG_SEVERITY_LOW) {
            lowCount++;
        }

        if (recentMessages.size() >= maxRecentMessages) {
            recentMessages.remove(0);
        }
        recentMessages.add(formatted);

        if (failFast && (severity == GL43C.GL_DEBUG_SEVERITY_HIGH || severity == GL43C.GL_DEBUG_SEVERITY_MEDIUM)) {
            throw new GlDebugException(formatted);
        }
    }

    public int highCount() {
        return highCount;
    }

    public int mediumCount() {
        return mediumCount;
    }

    public int lowCount() {
        return lowCount;
    }

    public int highOrMediumCount() {
        return highCount + mediumCount;
    }

    public List<String> recentMessages() {
        return List.copyOf(recentMessages);
    }

    public void assertNoHighOrMediumErrors() {
        if (highOrMediumCount() > 0) {
            throw new GlDebugException(
                "Detected " + highOrMediumCount() + " HIGH/MEDIUM GL debug errors:\n"
                    + String.join("\n", recentMessages)
            );
        }
    }

    public void resetCounts() {
        highCount = 0;
        mediumCount = 0;
        lowCount = 0;
        recentMessages.clear();
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL43C.glDebugMessageCallback(null, 0L);
            callback.free();
        }
    }

    private static String severityName(int severity) {
        return switch (severity) {
            case GL43C.GL_DEBUG_SEVERITY_HIGH -> "HIGH";
            case GL43C.GL_DEBUG_SEVERITY_MEDIUM -> "MEDIUM";
            case GL43C.GL_DEBUG_SEVERITY_LOW -> "LOW";
            default -> "UNKNOWN(0x" + Integer.toHexString(severity) + ")";
        };
    }

    private static String sourceName(int source) {
        return switch (source) {
            case GL43C.GL_DEBUG_SOURCE_API -> "API";
            case GL43C.GL_DEBUG_SOURCE_WINDOW_SYSTEM -> "WINDOW_SYSTEM";
            case GL43C.GL_DEBUG_SOURCE_SHADER_COMPILER -> "SHADER_COMPILER";
            case GL43C.GL_DEBUG_SOURCE_THIRD_PARTY -> "THIRD_PARTY";
            case GL43C.GL_DEBUG_SOURCE_APPLICATION -> "APPLICATION";
            case GL43C.GL_DEBUG_SOURCE_OTHER -> "OTHER";
            default -> "0x" + Integer.toHexString(source);
        };
    }

    private static String typeName(int type) {
        return switch (type) {
            case GL43C.GL_DEBUG_TYPE_ERROR -> "ERROR";
            case GL43C.GL_DEBUG_TYPE_DEPRECATED_BEHAVIOR -> "DEPRECATED";
            case GL43C.GL_DEBUG_TYPE_UNDEFINED_BEHAVIOR -> "UNDEFINED";
            case GL43C.GL_DEBUG_TYPE_PORTABILITY -> "PORTABILITY";
            case GL43C.GL_DEBUG_TYPE_PERFORMANCE -> "PERFORMANCE";
            case GL43C.GL_DEBUG_TYPE_MARKER -> "MARKER";
            case GL43C.GL_DEBUG_TYPE_OTHER -> "OTHER";
            default -> "0x" + Integer.toHexString(type);
        };
    }
}
