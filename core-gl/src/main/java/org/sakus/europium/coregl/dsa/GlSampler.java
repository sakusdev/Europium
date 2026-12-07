package org.sakus.europium.coregl.dsa;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GL46C;

/**
 * Pure OpenGL 4.5/4.6 DSA sampler object wrapper ({@code glCreateSamplers}).
 * Decouples sampling parameters from texture objects so the same texture can be sampled across
 * passes without mutating texture state.
 */
public final class GlSampler implements AutoCloseable {
    private final int id;
    private boolean closed;

    public GlSampler() {
        this.id = GL45C.glCreateSamplers();
        if (this.id == 0) {
            throw new IllegalStateException("glCreateSamplers returned 0");
        }
    }

    public void setParameter(int pname, int param) {
        ensureOpen();
        GL33C.glSamplerParameteri(id, pname, param);
    }

    public void setParameterFloat(int pname, float param) {
        ensureOpen();
        GL33C.glSamplerParameterf(id, pname, param);
    }

    public void setFilter(int minFilter, int magFilter) {
        setParameter(GL11C.GL_TEXTURE_MIN_FILTER, minFilter);
        setParameter(GL11C.GL_TEXTURE_MAG_FILTER, magFilter);
    }

    public void setWrap(int wrapS, int wrapT) {
        setParameter(GL11C.GL_TEXTURE_WRAP_S, wrapS);
        setParameter(GL11C.GL_TEXTURE_WRAP_T, wrapT);
    }

    public void setWrap(int wrapS, int wrapT, int wrapR) {
        setParameter(GL11C.GL_TEXTURE_WRAP_S, wrapS);
        setParameter(GL11C.GL_TEXTURE_WRAP_T, wrapT);
        setParameter(GL12C.GL_TEXTURE_WRAP_R, wrapR);
    }

    public void setLodRange(float minLod, float maxLod) {
        setParameterFloat(GL12C.GL_TEXTURE_MIN_LOD, minLod);
        setParameterFloat(GL12C.GL_TEXTURE_MAX_LOD, maxLod);
    }

    public void setLodBias(float bias) {
        setParameterFloat(GL14C.GL_TEXTURE_LOD_BIAS, bias);
    }

    public void setCompare(int compareMode, int compareFunc) {
        setParameter(GL14C.GL_TEXTURE_COMPARE_MODE, compareMode);
        setParameter(GL14C.GL_TEXTURE_COMPARE_FUNC, compareFunc);
    }

    public float setMaxAnisotropy(float requestedMax) {
        ensureOpen();
        if (!Float.isFinite(requestedMax)) {
            throw new IllegalArgumentException("requestedMax must be finite");
        }
        float hwMax = Math.max(1.0f, GL11C.glGetFloat(GL46C.GL_MAX_TEXTURE_MAX_ANISOTROPY));
        float clamped = Math.max(1.0f, Math.min(requestedMax, hwMax));
        GL33C.glSamplerParameterf(id, GL46C.GL_TEXTURE_MAX_ANISOTROPY, clamped);
        return clamped;
    }

    public void setLabel(String label) {
        ensureOpen();
        GlDebugLabels.labelSampler(id, label);
    }

    public int id() {
        return id;
    }

    public boolean isClosed() {
        return closed;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GlSampler(" + id + ") is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL33C.glDeleteSamplers(id);
        }
    }
}
