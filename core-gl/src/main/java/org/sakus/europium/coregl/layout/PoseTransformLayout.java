package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for {@code PoseTransform} (96 bytes, SPEC M3).
 * Stores current and previous frame 3x4 row-major camera-relative affine matrices.
 */
public final class PoseTransformLayout {
    public static final int ALIGNMENT = 16;
    public static final int SIZE_BYTES = 96;

    public static final int OFFSET_CURR_ROW0 = 0;
    public static final int OFFSET_CURR_ROW1 = 16;
    public static final int OFFSET_CURR_ROW2 = 32;
    public static final int OFFSET_PREV_ROW0 = 48;
    public static final int OFFSET_PREV_ROW1 = 64;
    public static final int OFFSET_PREV_ROW2 = 80;

    private PoseTransformLayout() {
    }

    public static void writeRow(long baseAddr, int rowOffset, float x, float y, float z, float w) {
        MemoryUtil.memPutFloat(baseAddr + rowOffset, x);
        MemoryUtil.memPutFloat(baseAddr + rowOffset + 4, y);
        MemoryUtil.memPutFloat(baseAddr + rowOffset + 8, z);
        MemoryUtil.memPutFloat(baseAddr + rowOffset + 12, w);
    }

    public static void writeCurrRows(long baseAddr, float[] rows12) {
        if (rows12.length < 12) {
            throw new IllegalArgumentException("rows12 requires 12 floats");
        }
        for (int i = 0; i < 12; i++) {
            MemoryUtil.memPutFloat(baseAddr + OFFSET_CURR_ROW0 + ((long) i << 2), rows12[i]);
        }
    }

    public static void writePrevRows(long baseAddr, float[] rows12) {
        if (rows12.length < 12) {
            throw new IllegalArgumentException("rows12 requires 12 floats");
        }
        for (int i = 0; i < 12; i++) {
            MemoryUtil.memPutFloat(baseAddr + OFFSET_PREV_ROW0 + ((long) i << 2), rows12[i]);
        }
    }

    public static float readFloat(long baseAddr, int rowOffset, int lane) {
        return MemoryUtil.memGetFloat(baseAddr + rowOffset + ((long) lane << 2));
    }
}
