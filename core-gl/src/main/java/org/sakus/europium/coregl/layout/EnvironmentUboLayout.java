package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std140} layout for {@code EnvironmentUBO} (192 bytes, UBO binding = 2).
 *
 * <pre>
 * layout(std140, binding = 2) uniform EnvironmentUBO {
 *     vec4 skyColorAndRain;          // offset 0   (16B)
 *     vec4 fogColorAndThunder;       // offset 16  (16B)
 *     vec4 sunColorAndDayTime;       // offset 32  (16B)
 *     vec4 moonDirAndPhase;          // offset 48  (16B)
 *     vec4 eyeAndDimension;          // offset 64  (16B)
 *     vec4 heldLightMainPosRange;    // offset 80  (16B)
 *     vec4 heldLightMainColorInt;    // offset 96  (16B)
 *     vec4 heldLightOffPosRange;     // offset 112 (16B)
 *     vec4 heldLightOffColorInt;     // offset 128 (16B)
 *     vec4 cameraDirAndWetness;      // offset 144 (16B)
 *     vec4 fogAndVision;             // offset 160 (16B)
 *     vec4 featureFlags;             // offset 176 (16B)
 * };
 * </pre>
 */
public final class EnvironmentUboLayout {
    public static final int ALIGNMENT = 16;
    public static final int SIZE_BYTES = 192;

    public static final int OFFSET_SKY_COLOR_RAIN = 0;
    public static final int OFFSET_FOG_COLOR_THUNDER = 16;
    public static final int OFFSET_SUN_COLOR_DAY_TIME = 32;
    public static final int OFFSET_MOON_DIR_PHASE = 48;
    public static final int OFFSET_EYE_AND_DIMENSION = 64;
    public static final int OFFSET_HELD_MAIN_POS_RANGE = 80;
    public static final int OFFSET_HELD_MAIN_COLOR_INT = 96;
    public static final int OFFSET_HELD_OFF_POS_RANGE = 112;
    public static final int OFFSET_HELD_OFF_COLOR_INT = 128;
    public static final int OFFSET_CAM_DIR_WETNESS = 144;
    public static final int OFFSET_FOG_AND_VISION = 160;
    public static final int OFFSET_FEATURE_FLAGS = 176;

    private EnvironmentUboLayout() {
    }

    public static void writeVec4(long baseAddr, int offset, float x, float y, float z, float w) {
        long addr = baseAddr + offset;
        MemoryUtil.memPutFloat(addr, x);
        MemoryUtil.memPutFloat(addr + 4L, y);
        MemoryUtil.memPutFloat(addr + 8L, z);
        MemoryUtil.memPutFloat(addr + 12L, w);
    }

    public static float readX(long baseAddr, int offset) {
        return MemoryUtil.memGetFloat(baseAddr + offset);
    }

    public static float readY(long baseAddr, int offset) {
        return MemoryUtil.memGetFloat(baseAddr + offset + 4L);
    }

    public static float readZ(long baseAddr, int offset) {
        return MemoryUtil.memGetFloat(baseAddr + offset + 8L);
    }

    public static float readW(long baseAddr, int offset) {
        return MemoryUtil.memGetFloat(baseAddr + offset + 12L);
    }
}
