package org.sakus.europium.coregl.dsa;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL45C;

/**
 * Pure OpenGL 4.5/4.6 Direct State Access (DSA) empty Vertex Array Object for programmable vertex pulling.
 */
public final class GlVertexArray implements AutoCloseable {
    private final int id;
    private boolean closed;

    public GlVertexArray() {
        this.id = GL45C.glCreateVertexArrays();
        if (this.id == 0) {
            throw new IllegalStateException("glCreateVertexArrays returned 0");
        }
    }

    public void setLabel(String label) {
        if (closed) {
            throw new IllegalStateException("GlVertexArray(" + id + ") is already closed");
        }
        GlDebugLabels.labelVertexArray(id, label);
    }

    public int id() {
        return id;
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL30C.glDeleteVertexArrays(id);
        }
    }
}
