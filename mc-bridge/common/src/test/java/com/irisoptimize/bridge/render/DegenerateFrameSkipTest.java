package com.irisoptimize.bridge.render;

import com.irisoptimize.coregl.math.ReversedZMath;
import com.irisoptimize.pipeline.section.CameraRelativeFrameState;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DegenerateFrameSkipTest {

    @Test
    void extractColumnMajorMatchesJomlColumnMajorLayout() {
        Matrix4f mat = new Matrix4f()
            .perspective((float) Math.toRadians(70.0), 854.0f / 480.0f, 0.05f, 768.0f)
            .rotateX(0.35f)
            .rotateY(-0.55f)
            .translate(1.25f, -3.5f, 7.75f);

        float[] expected = new float[16];
        mat.get(expected);

        float[] actual = new float[16];
        IrisOptimizeWorldRenderer.extractColumnMajor(mat, actual);

        assertArrayEquals(expected, actual, 0.0f);
    }

    @Test
    void zeroFovPreTickFrameIsSkippedCleanlyWithoutPollutingPrevFrameHistory() {
        IrisOptimizeWorldRenderer renderer = new IrisOptimizeWorldRenderer();
        CameraRelativeFrameState frameState = new CameraRelativeFrameState();

        float[] viewArr = new float[16];
        Matrix4f viewMat = new Matrix4f().lookAt(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f);
        IrisOptimizeWorldRenderer.extractColumnMajor(viewMat, viewArr);

        // Reproduce Minecraft GameRenderer Frame-0 fov=0.0f -> +Infinity diagonal projection
        Matrix4f zeroFovProj = new Matrix4f().perspective(0.0f, 854.0f / 480.0f, 0.05f, 768.0f);
        float[] zeroFovArr = new float[16];
        IrisOptimizeWorldRenderer.extractColumnMajor(zeroFovProj, zeroFovArr);
        assertTrue(Float.isInfinite(zeroFovArr[0]) && Float.isInfinite(zeroFovArr[5]));
        assertFalse(ReversedZMath.isFiniteMat4(zeroFovArr));

        // Direct updateFromMatrices reproduces the legacy IllegalStateException crash
        assertThrows(IllegalStateException.class, () -> frameState.updateFromMatrices(
            10.5, 65.0, -20.25,
            10.5, 65.0, -20.25,
            viewArr, viewArr, zeroFovArr
        ));

        // WorldRenderer skips Frame 0 cleanly and keeps hasPrevFrame == false
        assertFalse(renderer.tryPrepareFrameState(
            frameState, 854, 480,
            10.5, 65.0, -20.25,
            viewArr, zeroFovArr,
            0.0f, 1.0f, 0.0f, 1.0f,
            0, 0.0f
        ));
        assertFalse(renderer.hasPrevFrame());
        assertEquals(0, renderer.frameIndex());
        assertTrue(renderer.loggedSkippedDegenerateFrame());

        // Second pre-tick degenerate frame also skips cleanly
        assertFalse(renderer.tryPrepareFrameState(
            frameState, 854, 480,
            11.0, 65.0, -20.0,
            viewArr, zeroFovArr,
            0.0f, 1.0f, 0.0f, 1.0f,
            0, 0.5f
        ));
        assertFalse(renderer.hasPrevFrame());
        assertEquals(0, renderer.frameIndex());

        // Next valid 70-degree frame initializes prevViewScratch cleanly from the valid frame
        Matrix4f validProj = new Matrix4f().perspective((float) Math.toRadians(70.0), 854.0f / 480.0f, 0.05f, 768.0f);
        float[] validProjArr = new float[16];
        IrisOptimizeWorldRenderer.extractColumnMajor(validProj, validProjArr);

        Matrix4f rotatedView = new Matrix4f().lookAt(0.0f, 0.0f, 0.0f, 0.3f, -0.1f, -0.95f, 0.0f, 1.0f, 0.0f);
        float[] rotatedViewArr = new float[16];
        IrisOptimizeWorldRenderer.extractColumnMajor(rotatedView, rotatedViewArr);

        assertTrue(renderer.tryPrepareFrameState(
            frameState, 854, 480,
            12.25, 65.5, -19.5,
            rotatedViewArr, validProjArr,
            0.0f, 1.0f, 0.0f, 1.0f,
            1, 0.0f
        ));
        // On first valid frame, effective prevCam == currCam -> delta == 0 (never polluted by skipped frames)
        assertEquals(0.0f, frameState.camDeltaToPrevX(), 0.0f);
        assertEquals(0.0f, frameState.camDeltaToPrevY(), 0.0f);
        assertEquals(0.0f, frameState.camDeltaToPrevZ(), 0.0f);
        assertArrayEquals(frameState.currViewProj(), frameState.prevViewProj(), 0.0f);

        renderer.commitFrameHistory(12.25, 65.5, -19.5, rotatedViewArr);
        assertTrue(renderer.hasPrevFrame());
        assertEquals(1, renderer.frameIndex());
        assertArrayEquals(rotatedViewArr, renderer.prevViewScratch(), 0.0f);

        // Level load resets frame tracking and once-per-load log flag
        renderer.resetFrameTracking();
        assertFalse(renderer.hasPrevFrame());
        assertEquals(0, renderer.frameIndex());
        assertFalse(renderer.loggedSkippedDegenerateFrame());
    }

    @Test
    void enforcesSingleRenderPerFrameUntilSetupTerrainResetsGuard() {
        IrisOptimizeWorldRenderer renderer = new IrisOptimizeWorldRenderer();
        assertFalse(renderer.isTerrainRenderedThisFrame());

        renderer.beginTerrainFrame();
        assertTrue(renderer.tryClaimTerrainRenderThisFrame());
        assertTrue(renderer.isTerrainRenderedThisFrame());
        assertFalse(renderer.tryClaimTerrainRenderThisFrame(), "Second terrain render in same frame must be blocked");

        renderer.beginTerrainFrame();
        assertFalse(renderer.isTerrainRenderedThisFrame());
        assertTrue(renderer.tryClaimTerrainRenderThisFrame(), "setupTerrain reset must allow next frame");
    }

    @Test
    void packAndUnpackSectionKeysRoundtripsNegativeCoordinatesAndQueuesLightDirtySections() {
        int[][] coords = {
            {0, 0, 0},
            {-62_500, -4, -1},
            {62_500, 19, -62_500},
            {-1, -20, 1023}
        };
        for (int[] c : coords) {
            long key = IrisOptimizeWorldRenderer.packSectionKey(c[0], c[1], c[2]);
            assertEquals(c[0], IrisOptimizeWorldRenderer.unpackSectionX(key));
            assertEquals(c[1], IrisOptimizeWorldRenderer.unpackSectionY(key));
            assertEquals(c[2], IrisOptimizeWorldRenderer.unpackSectionZ(key));
        }

        IrisOptimizeWorldRenderer renderer = new IrisOptimizeWorldRenderer();
        renderer.queueLightDirtySection(-3, 4, 7);
        renderer.queueLightDirtySection(-3, 4, 7); // deduplicated consecutive
        renderer.queueLightDirtySection(10, -2, -5);
        assertEquals(2, renderer.lightDirtyQueueSize());
    }
}
