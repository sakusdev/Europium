package org.sakus.europium.pipeline.light;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClusteredLightManagerTest {
    @Test
    void tracksDynamicLightsWithinMaxCapacityAndFits128MbBudget() {
        assertTrue(ClusteredLightManager.TOTAL_BUFFER_BYTES < 2L * 1024L * 1024L);
        try (ClusteredLightManager mgr = new ClusteredLightManager()) {
            mgr.beginFrameLights();
            assertEquals(0, mgr.lightCount());
            assertTrue(mgr.addPointLight(1.0f, 2.0f, -3.0f, 8.0f, 1.0f, 0.7f, 0.3f, 2.0f));
            assertEquals(1, mgr.lightCount());
            assertFalse(mgr.addPointLight(0f, 0f, 0f, 0.0f, 1f, 1f, 1f, 1f));
            for (int i = 1; i < ClusteredLightManager.MAX_LIGHTS; i++) {
                assertTrue(mgr.addPointLight(i, 0f, -5f, 4f, 1f, 1f, 1f, 1f));
            }
            assertFalse(mgr.addPointLight(0f, 0f, -5f, 4f, 1f, 1f, 1f, 1f));
            mgr.beginFrameLights();
            assertEquals(0, mgr.lightCount());
        }
    }
}
