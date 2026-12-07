package org.sakus.europium.coregl.state;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;

/**
 * Zero-allocation OpenGL pixel unpack state isolation and host buffer bounds helpers.
 *
 * <p>Protects DSA texture uploads ({@code glTextureSubImage2D/3D}, {@code glCompressedTextureSubImage3D})
 * from external/vanilla {@code GL_UNPACK_*} and {@code GL_PIXEL_UNPACK_BUFFER} state left on the
 * shared OpenGL context.
 */
public final class GlPixelUnpackState {
    private GlPixelUnpackState() {
    }

    /**
     * Prepares a tightly packed host-pointer texture upload with ZERO {@code glGet*} calls.
     * Unbinds {@code GL_PIXEL_UNPACK_BUFFER = 0} and sets all {@code GL_UNPACK_*} offsets/strides to
     * {@code 0} with {@code GL_UNPACK_ALIGNMENT = 1}.
     */
    public static void prepareTightHostUnpack() {
        GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
        resetUnpackParams(1);
    }

    /**
     * Prepares a tightly packed PBO-backed texture upload with ZERO {@code glGet*} calls.
     * Binds {@code GL_PIXEL_UNPACK_BUFFER = pboBufferId} and sets all 7 {@code GL_UNPACK_*} flags/strides
     * to {@code 0} with {@code GL_UNPACK_ALIGNMENT = 4}.
     */
    public static void prepareTightPboUnpack(int pboBufferId) {
        if (pboBufferId <= 0) {
            throw new IllegalArgumentException("pboBufferId must be > 0, got " + pboBufferId);
        }
        GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, pboBufferId);
        resetUnpackParams(4);
    }

    /**
     * Restores the OpenGL default pixel unpack state with ZERO {@code glGet*} calls:
     * {@code GL_PIXEL_UNPACK_BUFFER = 0}, all 7 {@code GL_UNPACK_*} flags/strides = {@code 0},
     * and {@code GL_UNPACK_ALIGNMENT = 4}.
     */
    public static void restoreDefaultUnpackState() {
        GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
        resetUnpackParams(4);
    }

    /**
     * Resets the 5 compressed-subimage unpack parameters honored by OpenGL 4.6 §8.7
     * ({@code GL_UNPACK_ROW_LENGTH}, {@code GL_UNPACK_SKIP_ROWS}, {@code GL_UNPACK_SKIP_PIXELS},
     * {@code GL_UNPACK_IMAGE_HEIGHT}, {@code GL_UNPACK_SKIP_IMAGES}) without altering the bound PBO.
     */
    public static void resetCompressedUnpackParams() {
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
        GL12C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL12C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
    }

    /**
     * Computes the exact tight byte count required for an unpacked {@code width x height x depth}
     * host buffer upload with {@code GL_UNPACK_ALIGNMENT = 1}.
     */
    public static long minimumTightBytes(int width, int height, int depth, int format, int type) {
        if (width <= 0 || height <= 0 || depth <= 0) {
            throw new IllegalArgumentException(
                "Invalid texture upload dimensions: " + width + "x" + height + "x" + depth
            );
        }
        int bytesPerPixel = bytesPerPixel(format, type);
        long texels = Math.multiplyExact(Math.multiplyExact((long) width, (long) height), (long) depth);
        return Math.multiplyExact(texels, (long) bytesPerPixel);
    }

    /**
     * Returns the tight compressed payload size in bytes for recognized BC4/BC5/BC7 formats,
     * or {@code 0L} for unrecognized formats (caller still requires non-empty buffer).
     */
    public static long minimumKnownCompressedBytes(int width, int height, int depthLayers, int compressedFormat) {
        if (width <= 0 || height <= 0 || depthLayers <= 0) {
            throw new IllegalArgumentException(
                "Invalid compressed upload dimensions: " + width + "x" + height + "x" + depthLayers
            );
        }
        int blockBytes = switch (compressedFormat) {
            case GL42C.GL_COMPRESSED_RGBA_BPTC_UNORM,
                 GL42C.GL_COMPRESSED_SRGB_ALPHA_BPTC_UNORM,
                 GL30C.GL_COMPRESSED_RG_RGTC2,
                 GL30C.GL_COMPRESSED_SIGNED_RG_RGTC2 -> 16;
            case GL30C.GL_COMPRESSED_RED_RGTC1,
                 GL30C.GL_COMPRESSED_SIGNED_RED_RGTC1 -> 8;
            default -> 0;
        };
        if (blockBytes == 0) {
            return 0L;
        }
        long blocksX = (width + 3L) / 4L;
        long blocksY = (height + 3L) / 4L;
        return Math.multiplyExact(Math.multiplyExact(blocksX * blocksY, (long) depthLayers), (long) blockBytes);
    }

    private static void resetUnpackParams(int alignment) {
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_LSB_FIRST, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
        GL12C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL12C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, alignment);
    }

    private static int bytesPerPixel(int format, int type) {
        int components = switch (format) {
            case GL11C.GL_RED,
                 GL30C.GL_RED_INTEGER,
                 GL11C.GL_GREEN,
                 GL11C.GL_BLUE,
                 GL11C.GL_ALPHA,
                 GL11C.GL_DEPTH_COMPONENT,
                 GL11C.GL_STENCIL_INDEX -> 1;
            case GL30C.GL_RG,
                 GL30C.GL_RG_INTEGER,
                 GL30C.GL_DEPTH_STENCIL -> 2;
            case GL11C.GL_RGB,
                 GL12C.GL_BGR,
                 GL30C.GL_RGB_INTEGER,
                 GL30C.GL_BGR_INTEGER -> 3;
            case GL11C.GL_RGBA,
                 GL12C.GL_BGRA,
                 GL30C.GL_RGBA_INTEGER,
                 GL30C.GL_BGRA_INTEGER -> 4;
            default -> throw new IllegalArgumentException(
                "Unsupported pixel format: 0x" + Integer.toHexString(format)
            );
        };

        return switch (type) {
            case GL11C.GL_UNSIGNED_BYTE, GL11C.GL_BYTE -> components;
            case GL11C.GL_UNSIGNED_SHORT, GL11C.GL_SHORT, GL30C.GL_HALF_FLOAT -> components * 2;
            case GL11C.GL_UNSIGNED_INT, GL11C.GL_INT, GL11C.GL_FLOAT -> components * 4;
            case GL12C.GL_UNSIGNED_BYTE_3_3_2, GL12C.GL_UNSIGNED_BYTE_2_3_3_REV -> 1;
            case GL12C.GL_UNSIGNED_SHORT_5_6_5,
                 GL12C.GL_UNSIGNED_SHORT_5_6_5_REV,
                 GL12C.GL_UNSIGNED_SHORT_4_4_4_4,
                 GL12C.GL_UNSIGNED_SHORT_4_4_4_4_REV,
                 GL12C.GL_UNSIGNED_SHORT_5_5_5_1,
                 GL12C.GL_UNSIGNED_SHORT_1_5_5_5_REV -> 2;
            case GL12C.GL_UNSIGNED_INT_8_8_8_8,
                 GL12C.GL_UNSIGNED_INT_8_8_8_8_REV,
                 GL12C.GL_UNSIGNED_INT_10_10_10_2,
                 GL12C.GL_UNSIGNED_INT_2_10_10_10_REV,
                 GL30C.GL_UNSIGNED_INT_24_8,
                 GL30C.GL_UNSIGNED_INT_10F_11F_11F_REV,
                 GL30C.GL_UNSIGNED_INT_5_9_9_9_REV -> 4;
            case GL30C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV -> 8;
            default -> throw new IllegalArgumentException(
                "Unsupported pixel type: 0x" + Integer.toHexString(type)
            );
        };
    }

    /**
     * Zero-allocation reusable snapshot of {@code GL_PIXEL_UNPACK_BUFFER_BINDING} and all 8 {@code GL_UNPACK_*}
     * store parameters.
     */
    public static final class Snapshot {
        private int pixelUnpackBufferBinding;
        private int swapBytes;
        private int lsbFirst;
        private int rowLength;
        private int skipRows;
        private int skipPixels;
        private int imageHeight;
        private int skipImages;
        private int alignment;
        private boolean captured;

        public void capture() {
            pixelUnpackBufferBinding = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
            swapBytes = GL11C.glGetInteger(GL11C.GL_UNPACK_SWAP_BYTES);
            lsbFirst = GL11C.glGetInteger(GL11C.GL_UNPACK_LSB_FIRST);
            rowLength = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
            skipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
            skipPixels = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
            imageHeight = GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT);
            skipImages = GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES);
            alignment = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
            captured = true;
        }

        public void restore() {
            if (!captured) {
                throw new IllegalStateException("GlPixelUnpackState.Snapshot.restore called before capture");
            }
            captured = false;
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, pixelUnpackBufferBinding);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, swapBytes);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_LSB_FIRST, lsbFirst);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, rowLength);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, skipRows);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, skipPixels);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, imageHeight);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, skipImages);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, alignment);
        }

        public boolean isCaptured() {
            return captured;
        }
    }
}
