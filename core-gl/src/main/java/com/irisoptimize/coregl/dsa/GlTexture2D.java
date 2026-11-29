package com.irisoptimize.coregl.dsa;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL45C;

import java.nio.ByteBuffer;

/**
 * Pure OpenGL 4.5/4.6 Direct State Access (DSA) immutable 2D texture wrapper.
 * Zero bind-to-edit calls; uses {@code glCreateTextures(GL_TEXTURE_2D)} and {@code glTextureStorage2D}.
 */
public final class GlTexture2D implements AutoCloseable {
    private final int id;
    private int internalFormat;
    private int width;
    private int height;
    private int levels;
    private boolean allocated;
    private boolean closed;

    public GlTexture2D() {
        this.id = GL45C.glCreateTextures(GL11C.GL_TEXTURE_2D);
        if (this.id == 0) {
            throw new IllegalStateException("glCreateTextures(GL_TEXTURE_2D) returned 0");
        }
    }

    public void allocateImmutable(int levels, int internalFormat, int width, int height) {
        ensureOpen();
        if (allocated) {
            throw new IllegalStateException("GlTexture2D storage is immutable and already allocated");
        }
        if (levels <= 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException(
                "Invalid texture dimensions: levels=" + levels + ", width=" + width + ", height=" + height
            );
        }
        GL45C.glTextureStorage2D(id, levels, internalFormat, width, height);
        this.levels = levels;
        this.internalFormat = internalFormat;
        this.width = width;
        this.height = height;
        this.allocated = true;
    }

    public void uploadSubImage(
        int level,
        int xOffset,
        int yOffset,
        int width,
        int height,
        int format,
        int type,
        ByteBuffer pixels
    ) {
        ensureAllocated();
        if (pixels == null) {
            throw new IllegalArgumentException("pixels must not be null");
        }
        validateSubRegion(level, xOffset, yOffset, width, height);
        GL45C.glTextureSubImage2D(id, level, xOffset, yOffset, width, height, format, type, pixels);
    }

    public void uploadSubImage(
        int level,
        int xOffset,
        int yOffset,
        int width,
        int height,
        int format,
        int type,
        long pixelsPtr
    ) {
        ensureAllocated();
        validateSubRegion(level, xOffset, yOffset, width, height);
        GL45C.nglTextureSubImage2D(id, level, xOffset, yOffset, width, height, format, type, pixelsPtr);
    }

    public void setParameter(int pname, int param) {
        ensureOpen();
        GL45C.glTextureParameteri(id, pname, param);
    }

    public void setFilter(int minFilter, int magFilter) {
        setParameter(GL11C.GL_TEXTURE_MIN_FILTER, minFilter);
        setParameter(GL11C.GL_TEXTURE_MAG_FILTER, magFilter);
    }

    public void setWrap(int wrapS, int wrapT) {
        setParameter(GL11C.GL_TEXTURE_WRAP_S, wrapS);
        setParameter(GL11C.GL_TEXTURE_WRAP_T, wrapT);
    }

    public int id() {
        return id;
    }

    public int internalFormat() {
        return internalFormat;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int levels() {
        return levels;
    }

    public boolean isAllocated() {
        return allocated;
    }

    public boolean isClosed() {
        return closed;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GlTexture2D(" + id + ") is already closed");
        }
    }

    private void ensureAllocated() {
        ensureOpen();
        if (!allocated) {
            throw new IllegalStateException("GlTexture2D(" + id + ") storage is not allocated");
        }
    }

    private void validateSubRegion(int level, int xOffset, int yOffset, int subW, int subH) {
        if (level < 0 || level >= levels) {
            throw new IllegalArgumentException("level " + level + " out of range [0, " + levels + ")");
        }
        int mipW = Math.max(1, width >> level);
        int mipH = Math.max(1, height >> level);
        if (xOffset < 0 || yOffset < 0 || subW <= 0 || subH <= 0
            || xOffset + subW > mipW || yOffset + subH > mipH) {
            throw new IllegalArgumentException(
                "Sub-region (" + xOffset + "," + yOffset + " " + subW + "x" + subH
                    + ") out of bounds for mip " + level + " (" + mipW + "x" + mipH + ")"
            );
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL11C.glDeleteTextures(id);
        }
    }
}
