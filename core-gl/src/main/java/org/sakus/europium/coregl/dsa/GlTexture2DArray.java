package org.sakus.europium.coregl.dsa;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.sakus.europium.coregl.state.GlPixelUnpackState;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL45C;

import java.nio.ByteBuffer;

/**
 * Pure OpenGL 4.5/4.6 Direct State Access (DSA) immutable {@code GL_TEXTURE_2D_ARRAY} wrapper.
 * Zero bind-to-edit calls; uses {@code glCreateTextures(GL_TEXTURE_2D_ARRAY)} and {@code glTextureStorage3D}.
 */
public final class GlTexture2DArray implements AutoCloseable {
    private final int id;
    private int internalFormat;
    private int width;
    private int height;
    private int layers;
    private int levels;
    private boolean allocated;
    private boolean closed;

    public GlTexture2DArray() {
        this.id = GL45C.glCreateTextures(GL30C.GL_TEXTURE_2D_ARRAY);
        if (this.id == 0) {
            throw new IllegalStateException("glCreateTextures(GL_TEXTURE_2D_ARRAY) returned 0");
        }
    }

    public void allocateImmutable(int levels, int internalFormat, int width, int height, int layers) {
        ensureOpen();
        if (allocated) {
            throw new IllegalStateException("GlTexture2DArray storage is immutable and already allocated");
        }
        if (levels <= 0 || width <= 0 || height <= 0 || layers <= 0) {
            throw new IllegalArgumentException(
                "Invalid texture array dimensions: levels=" + levels
                    + ", width=" + width + ", height=" + height + ", layers=" + layers
            );
        }
        GL45C.glTextureStorage3D(id, levels, internalFormat, width, height, layers);
        this.levels = levels;
        this.internalFormat = internalFormat;
        this.width = width;
        this.height = height;
        this.layers = layers;
        this.allocated = true;
    }

    public void uploadLayerSubImage(
        int level,
        int xOffset,
        int yOffset,
        int layerOffset,
        int width,
        int height,
        int depthLayers,
        int format,
        int type,
        ByteBuffer pixels
    ) {
        ensureAllocated();
        if (pixels == null) {
            throw new IllegalArgumentException("pixels must not be null");
        }
        validateSubRegion(level, xOffset, yOffset, layerOffset, width, height, depthLayers);
        long requiredBytes = GlPixelUnpackState.minimumTightBytes(width, height, depthLayers, format, type);
        if (pixels.remaining() < requiredBytes) {
            throw new IllegalArgumentException(
                "pixels buffer remaining (" + pixels.remaining() + ") < required " + requiredBytes + " bytes"
            );
        }
        GlPixelUnpackState.prepareTightHostUnpack();
        try {
            GL45C.glTextureSubImage3D(
                id, level, xOffset, yOffset, layerOffset, width, height, depthLayers, format, type, pixels
            );
        } finally {
            GlPixelUnpackState.restoreDefaultUnpackState();
        }
    }

    public void uploadLayerSubImage(
        int level,
        int xOffset,
        int yOffset,
        int layerOffset,
        int width,
        int height,
        int depthLayers,
        int format,
        int type,
        long pixelsPtr
    ) {
        ensureAllocated();
        if (pixelsPtr == 0L) {
            throw new IllegalArgumentException("pixelsPtr must be non-null");
        }
        validateSubRegion(level, xOffset, yOffset, layerOffset, width, height, depthLayers);
        GlPixelUnpackState.prepareTightHostUnpack();
        try {
            GL45C.nglTextureSubImage3D(
                id, level, xOffset, yOffset, layerOffset, width, height, depthLayers, format, type, pixelsPtr
            );
        } finally {
            GlPixelUnpackState.restoreDefaultUnpackState();
        }
    }

    public void uploadCompressedLayer(
        int level,
        int xOffset,
        int yOffset,
        int layerOffset,
        int width,
        int height,
        int depthLayers,
        int compressedFormat,
        ByteBuffer data
    ) {
        ensureAllocated();
        if (data == null || !data.hasRemaining()) {
            throw new IllegalArgumentException("compressed data must be non-null and non-empty");
        }
        validateSubRegion(level, xOffset, yOffset, layerOffset, width, height, depthLayers);
        long knownMinBytes = GlPixelUnpackState.minimumKnownCompressedBytes(width, height, depthLayers, compressedFormat);
        if (knownMinBytes > 0L && data.remaining() < knownMinBytes) {
            throw new IllegalArgumentException(
                "compressed data remaining (" + data.remaining() + ") < required " + knownMinBytes + " bytes"
            );
        }
        GlPixelUnpackState.prepareTightHostUnpack();
        try {
            GL45C.glCompressedTextureSubImage3D(
                id, level, xOffset, yOffset, layerOffset, width, height, depthLayers, compressedFormat, data
            );
        } finally {
            GlPixelUnpackState.restoreDefaultUnpackState();
        }
    }

    public void uploadCompressedLayer(
        int level,
        int xOffset,
        int yOffset,
        int layerOffset,
        int width,
        int height,
        int depthLayers,
        int compressedFormat,
        int imageSize,
        long dataPtrOrPboOffset
    ) {
        ensureAllocated();
        if (imageSize <= 0) {
            throw new IllegalArgumentException("imageSize must be > 0, got " + imageSize);
        }
        validateSubRegion(level, xOffset, yOffset, layerOffset, width, height, depthLayers);
        GlPixelUnpackState.resetCompressedUnpackParams();
        GL45C.nglCompressedTextureSubImage3D(
            id,
            level,
            xOffset,
            yOffset,
            layerOffset,
            width,
            height,
            depthLayers,
            compressedFormat,
            imageSize,
            dataPtrOrPboOffset
        );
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

    public void generateMipmap() {
        ensureAllocated();
        GL45C.glGenerateTextureMipmap(id);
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

    public int layers() {
        return layers;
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
            throw new IllegalStateException("GlTexture2DArray(" + id + ") is already closed");
        }
    }

    private void ensureAllocated() {
        ensureOpen();
        if (!allocated) {
            throw new IllegalStateException("GlTexture2DArray(" + id + ") storage is not allocated");
        }
    }

    private void validateSubRegion(
        int level,
        int xOffset,
        int yOffset,
        int layerOffset,
        int subW,
        int subH,
        int depthLayers
    ) {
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
        if (layerOffset < 0 || depthLayers <= 0 || layerOffset + depthLayers > layers) {
            throw new IllegalArgumentException(
                "Layer range [" + layerOffset + ", " + (layerOffset + depthLayers)
                    + ") out of bounds for layers=" + layers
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
