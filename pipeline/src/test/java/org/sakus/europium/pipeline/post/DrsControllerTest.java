package org.sakus.europium.pipeline.post;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrsControllerTest {
    @Test
    void clampsScaleWithin070To100AndProducesBalancedHaltonJitter() {
        DrsController drs = new DrsController(10.0f);
        assertEquals(1.00f, drs.currentScale(), 1e-4f);

        for (int i = 0; i < 40; i++) {
            drs.recordGpuFrameTimeMs(18.0f);
        }
        assertEquals(DrsController.MIN_SCALE, drs.currentScale(), 1e-4f);

        for (int i = 0; i < 100; i++) {
            drs.recordGpuFrameTimeMs(4.0f);
        }
        assertEquals(DrsController.MAX_SCALE, drs.currentScale(), 1e-4f);

        for (int f = 0; f < DrsController.HALTON_SEQUENCE_LENGTH; f++) {
            float jx = DrsController.haltonJitterX(f);
            float jy = DrsController.haltonJitterY(f);
            assertTrue(jx >= -0.5f && jx <= 0.5f);
            assertTrue(jy >= -0.5f && jy <= 0.5f);
        }
    }
}
