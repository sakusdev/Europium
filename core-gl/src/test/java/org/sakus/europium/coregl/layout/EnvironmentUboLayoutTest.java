package org.sakus.europium.coregl.layout;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EnvironmentUboLayoutTest {
    @Test
    void sizeOffsetsAndRoundTripMatchStd140() {
        assertEquals(16, EnvironmentUboLayout.ALIGNMENT);
        assertEquals(192, EnvironmentUboLayout.SIZE_BYTES);
        assertEquals(0, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN);
        assertEquals(16, EnvironmentUboLayout.OFFSET_FOG_COLOR_THUNDER);
        assertEquals(32, EnvironmentUboLayout.OFFSET_SUN_COLOR_DAY_TIME);
        assertEquals(48, EnvironmentUboLayout.OFFSET_MOON_DIR_PHASE);
        assertEquals(64, EnvironmentUboLayout.OFFSET_EYE_AND_DIMENSION);
        assertEquals(80, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE);
        assertEquals(96, EnvironmentUboLayout.OFFSET_HELD_MAIN_COLOR_INT);
        assertEquals(112, EnvironmentUboLayout.OFFSET_HELD_OFF_POS_RANGE);
        assertEquals(128, EnvironmentUboLayout.OFFSET_HELD_OFF_COLOR_INT);
        assertEquals(144, EnvironmentUboLayout.OFFSET_CAM_DIR_WETNESS);
        assertEquals(160, EnvironmentUboLayout.OFFSET_FOG_AND_VISION);
        assertEquals(176, EnvironmentUboLayout.OFFSET_FEATURE_FLAGS);

        long ptr = MemoryUtil.nmemCalloc(1L, EnvironmentUboLayout.SIZE_BYTES);
        try {
            EnvironmentUboLayout.writeVec4(ptr, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN, 0.25f, 0.50f, 0.75f, 0.80f);
            EnvironmentUboLayout.writeVec4(ptr, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE, 0.3f, -0.2f, 0.5f, 14.0f);
            EnvironmentUboLayout.writeVec4(ptr, EnvironmentUboLayout.OFFSET_FEATURE_FLAGS, 1.0f, 1.0f, 1.0f, 1.0f);

            assertEquals(0.25f, EnvironmentUboLayout.readX(ptr, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN), 1e-6f);
            assertEquals(0.50f, EnvironmentUboLayout.readY(ptr, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN), 1e-6f);
            assertEquals(0.75f, EnvironmentUboLayout.readZ(ptr, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN), 1e-6f);
            assertEquals(0.80f, EnvironmentUboLayout.readW(ptr, EnvironmentUboLayout.OFFSET_SKY_COLOR_RAIN), 1e-6f);

            assertEquals(0.3f, EnvironmentUboLayout.readX(ptr, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE), 1e-6f);
            assertEquals(-0.2f, EnvironmentUboLayout.readY(ptr, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE), 1e-6f);
            assertEquals(0.5f, EnvironmentUboLayout.readZ(ptr, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE), 1e-6f);
            assertEquals(14.0f, EnvironmentUboLayout.readW(ptr, EnvironmentUboLayout.OFFSET_HELD_MAIN_POS_RANGE), 1e-6f);

            assertEquals(1.0f, EnvironmentUboLayout.readX(ptr, EnvironmentUboLayout.OFFSET_FEATURE_FLAGS), 1e-6f);
            assertEquals(1.0f, EnvironmentUboLayout.readW(ptr, EnvironmentUboLayout.OFFSET_FEATURE_FLAGS), 1e-6f);
        } finally {
            MemoryUtil.nmemFree(ptr);
        }
    }
}
