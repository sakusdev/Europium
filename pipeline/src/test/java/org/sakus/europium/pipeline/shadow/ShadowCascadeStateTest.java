package org.sakus.europium.pipeline.shadow;

import org.sakus.europium.pipeline.section.CameraRelativeFrameState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShadowCascadeStateTest {
    @Test
    void cachesStaticShadowMapUntilSunRotatesQuarterDegTexelSnapsOrSectionDirties() {
        ShadowCascadeState cascade = new ShadowCascadeState();
        CameraRelativeFrameState state = new CameraRelativeFrameState();
        float[] view = new float[16];
        float[] proj = new float[16];
        CameraRelativeFrameState.buildLookDirectionViewMatrix(0f, 0f, -1f, 0f, 1f, 0f, view);
        CameraRelativeFrameState.buildVanillaPerspectiveMatrix((float) Math.toRadians(70.0), 1.5f, 0.05f, 512f, proj);
        state.updateFromMatrices(100.0, 64.0, 100.0, 100.0, 64.0, 100.0, view, view, proj);
        state.setLightingAndTiming(0.3f, 0.9f, 0.2f, 1.0f, 0f, 0f, 1280, 720, 0, 0f, 1.0f, 0);

        assertTrue(cascade.updateForFrame(state, 1024, false));
        assertFalse(cascade.updateForFrame(state, 1024, false));

        // Sub-texel camera jitter does not invalidate static SM cache
        state.updateFromMatrices(100.01, 64.0, 100.01, 100.0, 64.0, 100.0, view, view, proj);
        assertFalse(cascade.updateForFrame(state, 1024, false));

        // Section update in range triggers static redraw
        assertTrue(cascade.updateForFrame(state, 1024, true));
        assertFalse(cascade.updateForFrame(state, 1024, false));

        // >= 0.25 deg sun move triggers static redraw
        state.setLightingAndTiming(0.35f, 0.88f, 0.2f, 1.0f, 0f, 0f, 1280, 720, 1, 0f, 1.0f, 1);
        assertTrue(cascade.updateForFrame(state, 1024, false));
    }
}
