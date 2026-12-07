package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std140} layout for {@code FrameUBO} (288 bytes, UBO binding = 0, SPEC C5 + M3 + §7.3).
 *
 * <pre>
 * layout(std140, binding = 0) uniform FrameUBO {
 *     mat4  currViewProj;         // offset 0   (64B)
 *     mat4  prevViewProj;         // offset 64  (64B)
 *     mat4  invCurrViewProj;      // offset 128 (64B)
 *     ivec3 camBlock; int _pad0;  // offset 192 (16B)
 *     vec3  camFrac;  float _pad1;// offset 208 (16B)
 *     vec3  camDeltaToPrev; float _pad2; // offset 224 (16B)
 *     vec4  sunDirAndIntensity;   // offset 240 (16B)
 *     vec4  jitterAndRes;         // offset 256 (16B: xy=jitter, zw=screenWidth/Height)
 *     uint  currTick;             // offset 272 (4B)
 *     float partialTick;          // offset 276 (4B)
 *     float drsScale;             // offset 280 (4B)
 *     uint  frameIndex;           // offset 284 (4B)
 * };
 * </pre>
 */
public final class FrameUboLayout {
    public static final int ALIGNMENT = 16;
    public static final int SIZE_BYTES = 288;

    public static final int OFFSET_CURR_VIEW_PROJ = 0;
    public static final int OFFSET_PREV_VIEW_PROJ = 64;
    public static final int OFFSET_INV_CURR_VIEW_PROJ = 128;
    public static final int OFFSET_CAM_BLOCK = 192;
    public static final int OFFSET_PAD0 = 204;
    public static final int OFFSET_CAM_FRAC = 208;
    public static final int OFFSET_PAD1 = 220;
    public static final int OFFSET_CAM_DELTA_TO_PREV = 224;
    public static final int OFFSET_PAD2 = 236;
    public static final int OFFSET_SUN_DIR_INTENSITY = 240;
    public static final int OFFSET_JITTER_AND_RES = 256;
    public static final int OFFSET_CURR_TICK = 272;
    public static final int OFFSET_PARTIAL_TICK = 276;
    public static final int OFFSET_DRS_SCALE = 280;
    public static final int OFFSET_FRAME_INDEX = 284;

    private FrameUboLayout() {
    }

    public static void writeMatrix(long baseAddr, int matrixOffset, float[] colMajor16) {
        if (colMajor16.length < 16) {
            throw new IllegalArgumentException("mat4 requires 16 floats");
        }
        long addr = baseAddr + matrixOffset;
        for (int i = 0; i < 16; i++) {
            MemoryUtil.memPutFloat(addr + ((long) i << 2), colMajor16[i]);
        }
    }

    public static float readMatrixElement(long baseAddr, int matrixOffset, int index) {
        return MemoryUtil.memGetFloat(baseAddr + matrixOffset + ((long) index << 2));
    }

    public static void writeCamBlock(long baseAddr, int x, int y, int z) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_CAM_BLOCK, x);
        MemoryUtil.memPutInt(baseAddr + OFFSET_CAM_BLOCK + 4, y);
        MemoryUtil.memPutInt(baseAddr + OFFSET_CAM_BLOCK + 8, z);
        MemoryUtil.memPutInt(baseAddr + OFFSET_PAD0, 0);
    }

    public static int readCamBlockX(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_CAM_BLOCK);
    }

    public static int readCamBlockY(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_CAM_BLOCK + 4);
    }

    public static int readCamBlockZ(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_CAM_BLOCK + 8);
    }

    public static void writeCamFrac(long baseAddr, float x, float y, float z) {
        MemoryUtil.memPutFloat(baseAddr + OFFSET_CAM_FRAC, x);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_CAM_FRAC + 4, y);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_CAM_FRAC + 8, z);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_PAD1, 0.0f);
    }

    public static float readCamFracX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_CAM_FRAC);
    }

    public static float readCamFracY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_CAM_FRAC + 4);
    }

    public static float readCamFracZ(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_CAM_FRAC + 8);
    }

    public static void writeCamDeltaToPrev(long baseAddr, float dx, float dy, float dz) {
        MemoryUtil.memPutFloat(baseAddr + OFFSET_CAM_DELTA_TO_PREV, dx);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_CAM_DELTA_TO_PREV + 4, dy);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_CAM_DELTA_TO_PREV + 8, dz);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_PAD2, 0.0f);
    }

    public static float readCamDeltaToPrevX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_CAM_DELTA_TO_PREV);
    }

    public static float readCamDeltaToPrevY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_CAM_DELTA_TO_PREV + 4);
    }

    public static float readCamDeltaToPrevZ(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_CAM_DELTA_TO_PREV + 8);
    }

    public static void writeSunDirAndIntensity(long baseAddr, float sx, float sy, float sz, float intensity) {
        MemoryUtil.memPutFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY, sx);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY + 4, sy);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY + 8, sz);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY + 12, intensity);
    }

    public static float readSunDirX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY);
    }

    public static float readSunDirY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY + 4);
    }

    public static float readSunDirZ(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY + 8);
    }

    public static float readSunIntensity(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_SUN_DIR_INTENSITY + 12);
    }

    public static void writeTimingAndViewport(
        long baseAddr,
        int currTick,
        float partialTick,
        float drsScale,
        int frameIndex,
        float jitterX,
        float jitterY,
        float screenWidth,
        float screenHeight
    ) {
        MemoryUtil.memPutFloat(baseAddr + OFFSET_JITTER_AND_RES, jitterX);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_JITTER_AND_RES + 4, jitterY);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_JITTER_AND_RES + 8, screenWidth);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_JITTER_AND_RES + 12, screenHeight);
        MemoryUtil.memPutInt(baseAddr + OFFSET_CURR_TICK, currTick);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_PARTIAL_TICK, partialTick);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_DRS_SCALE, drsScale);
        MemoryUtil.memPutInt(baseAddr + OFFSET_FRAME_INDEX, frameIndex);
    }

    public static float readJitterX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_JITTER_AND_RES);
    }

    public static float readJitterY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_JITTER_AND_RES + 4);
    }

    public static float readScreenWidth(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_JITTER_AND_RES + 8);
    }

    public static float readScreenHeight(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_JITTER_AND_RES + 12);
    }

    public static int readCurrTick(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_CURR_TICK);
    }

    public static float readPartialTick(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_PARTIAL_TICK);
    }

    public static float readDrsScale(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_DRS_SCALE);
    }

    public static int readFrameIndex(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_FRAME_INDEX);
    }
}
