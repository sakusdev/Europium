package org.sakus.europium.coregl.debug;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL43C;

/**
 * Pure OpenGL 4.3+ Core ({@code GL_KHR_debug}) object label and debug group helpers for
 * RenderDoc / NVIDIA Nsight / AMD Radeon GPU Profiler captures.
 */
public final class GlDebugLabels {
    public static final int MAX_LABEL_CHARS = 255;

    private GlDebugLabels() {
    }

    public static void labelBuffer(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL43C.GL_BUFFER, id, clamped);
            }
        }
    }

    public static void labelTexture(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL11C.GL_TEXTURE, id, clamped);
            }
        }
    }

    public static void labelFramebuffer(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL30C.GL_FRAMEBUFFER, id, clamped);
            }
        }
    }

    public static void labelVertexArray(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL30C.GL_VERTEX_ARRAY, id, clamped);
            }
        }
    }

    public static void labelSampler(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL43C.GL_SAMPLER, id, clamped);
            }
        }
    }

    public static void labelProgram(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL43C.GL_PROGRAM, id, clamped);
            }
        }
    }

    public static void labelShader(int id, String label) {
        if (id > 0) {
            String clamped = clamp(label);
            if (clamped != null) {
                GL43C.glObjectLabel(GL43C.GL_SHADER, id, clamped);
            }
        }
    }

    public static void pushGroup(int id, String message) {
        String clamped = clamp(message);
        if (clamped != null) {
            GL43C.glPushDebugGroup(GL43C.GL_DEBUG_SOURCE_APPLICATION, id, clamped);
        } else {
            GL43C.glPushDebugGroup(GL43C.GL_DEBUG_SOURCE_APPLICATION, id, "pass");
        }
    }

    public static void popGroup() {
        GL43C.glPopDebugGroup();
    }

    static String clamp(String label) {
        if (label == null || label.isEmpty()) {
            return null;
        }
        if (label.length() <= MAX_LABEL_CHARS) {
            return label;
        }
        return label.substring(0, MAX_LABEL_CHARS);
    }
}
