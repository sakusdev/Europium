package org.sakus.europium.coregl.dsa;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.sakus.europium.coregl.state.GlPixelUnpackState;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL45C;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/**
 * Pure OpenGL 4.5/4.6 Direct State Access (DSA) immutable 3D texture wrapper.
 * Zero bind-to-edit calls; uses {@code glCreateTextures(GL_TEXTURE_3D)} and {@code glTextureStorage3D}.
 */
public final class GlTexture3D implements AutoCloseable {
    private final int id;
    private int internalFormat;
    private int width;
    private int height;
    private int depth;
    private int levels;
    private boolean allocated;
    private boolean closed;

    public GlTexture3D() {
        this.id = GL45C.glCreateTextures(GL12C.GL_TEXTURE_3D);
        if (this.id == 0) {
            throw new IllegalStateException("glCreateTextures(GL_TEXTURE_3D) returned 0");
        }
    }

    public void allocateImmutable(int levels, int internalFormat, int width, int height, int depth) {
        ensureOpen();
        if (allocated) {
            throw new IllegalStateException("GlTexture3D storage is immutable and already allocated");
        }
        if (levels <= 0 || width <= 0 || height <= 0 || depth <= 0) {
            throw new IllegalArgumentException(
                "Invalid 3D texture dimensions: levels=" + levels
                    + ", width=" + width + ", height=" + height + ", depth=" + depth
            );
        }
        GL45C.glTextureStorage3D(id, levels, internalFormat, width, height, depth);
        this.levels = levels;
        this.internalFormat = internalFormat;
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.allocated = true;
    }

    public void uploadSubImage(
        int level,
        int xOffset,
        int yOffset,
        int zOffset,
        int width,
        int height,
        int depth,
        int format,
        int type,
        ByteBuffer pixels
    ) {
        ensureAllocated();
        if (pixels == null) {
            throw new IllegalArgumentException("pixels must not be null");
        }
        validateSubRegion(level, xOffset, yOffset, zOffset, width, height, depth);
        long requiredBytes = GlPixelUnpackState.minimumTightBytes(width, height, depth, format, type);
        if (pixels.remaining() < requiredBytes) {
            throw new IllegalArgumentException(
                "pixels buffer remaining (" + pixels.remaining() + ") < required " + requiredBytes + " bytes"
            );
        }
        GlPixelUnpackState.prepareTightHostUnpack();
        try {
            GL45C.glTextureSubImage3D(
                id, level, xOffset, yOffset, zOffset, width, height, depth, format, type, pixels
            );
        } finally {
            GlPixelUnpackState.restoreDefaultUnpackState();
        }
    }

    public void uploadSubImage(
        int level,
        int xOffset,
        int yOffset,
        int zOffset,
        int width,
        int height,
        int depth,
        int format,
        int type,
        IntBuffer pixels
    ) {
        ensureAllocated();
        if (pixels == null) {
            throw new IllegalArgumentException("pixels must not be null");
        }
        validateSubRegion(level, xOffset, yOffset, zOffset, width, height, depth);
        long requiredBytes = GlPixelUnpackState.minimumTightBytes(width, height, depth, format, type);
        long availableBytes = (long) pixels.remaining() * Integer.BYTES;
        if (availableBytes < requiredBytes) {
            throw new IllegalArgumentException(
                "pixels IntBuffer remaining bytes (" + availableBytes + ") < required " + requiredBytes + " bytes"
            );
        }
        GlPixelUnpackState.prepareTightHostUnpack();
        try {
            GL45C.glTextureSubImage3D(
                id, level, xOffset, yOffset, zOffset, width, height, depth, format, type, pixels
            );
        } finally {
            GlPixelUnpackState.restoreDefaultUnpackState();
        }
    }

    public void uploadSubImage(
        int level,
        int xOffset,
        int yOffset,
        int zOffset,
        int width,
        int height,
        int depth,
        int format,
        int type,
        long pixelsPtr
    ) {
        ensureAllocated();
        if (pixelsPtr == 0L) {
            throw new IllegalArgumentException("pixelsPtr must be non-null");
        }
        validateSubRegion(level, xOffset, yOffset, zOffset, width, height, depth);
        GlPixelUnpackState.prepareTightHostUnpack();
        try {
            GL45C.nglTextureSubImage3D(
                id, level, xOffset, yOffset, zOffset, width, height, depth, format, type, pixelsPtr
            );
        } finally {
            GlPixelUnpackState.restoreDefaultUnpackState();
        }
    }

    public void setParameter(int pname, int param) {
        ensureOpen();
        GL45C.glTextureParameteri(id, pname, param);
    }

    public void setFilter(int minFilter, int magFilter) {
        setParameter(GL11C.GL_TEXTURE_MIN_FILTER, minFilter);
        setParameter(GL11C.GL_TEXTURE_MAG_FILTER, magFilter);
    }

    public void setWrap(int wrapS, int wrapT, int wrapR) {
        setParameter(GL11C.GL_TEXTURE_WRAP_S, wrapS);
        setParameter(GL11C.GL_TEXTURE_WRAP_T, wrapT);
        setParameter(GL12C.GL_TEXTURE_WRAP_R, wrapR);
    }

    public void invalidateImage(int level) {
        ensureAllocated();
        if (level < 0 || level >= levels) {
            throw new IllegalArgumentException("level " + level + " out of range [0, " + levels + ")");
        }
        GL43C.glInvalidateTexImage(id, level);
    }

    public void setLabel(String label) {
        ensureOpen();
        GlDebugLabels.labelTexture(id, label);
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

    public int depth() {
        return depth;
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
            throw new IllegalStateException("GlTexture3D(" + id + ") is already closed");
        }
    }

    private void ensureAllocated() {
        ensureOpen();
        if (!allocated) {
            throw new IllegalStateException("GlTexture3D(" + id + ") storage is not allocated");
        }
    }

    private void validateSubRegion(
        int level,
        int xOffset,
        int yOffset,
        int zOffset,
        int subW,
        int subH,
        int subD
    ) {
        if (level < 0 || level >= levels) {
            throw new IllegalArgumentException("level " + level + " out of range [0, " + levels + ")");
        }
        int mipW = Math.max(1, width >> level);
        int mipH = Math.max(1, height >> level);
        int mipD = Math.max(1, depth >> level);
        if (xOffset < 0 || yOffset < 0 || zOffset < 0
            || subW <= 0 || subH <= 0 || subD <= 0
            || xOffset + subW > mipW || yOffset + subH > mipH || zOffset + subD > mipD) {
            throw new IllegalArgumentException(
                "Sub-region (" + xOffset + "," + yOffset + "," + zOffset + " "
                    + subW + "x" + subH + "x" + subD
                    + ") out of bounds for mip " + level + " (" + mipW + "x" + mipH + "x" + mipD + ")"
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
