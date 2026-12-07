package org.sakus.europium.coregl.math;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReversedZMathTest {

    private static float[] makeVanillaPerspective(float fovYRadians, float aspect, float near, float far) {
        float f = 1.0f / (float) Math.tan(fovYRadians * 0.5);
        float[] m = new float[16];
        m[0] = f / aspect;
        m[5] = f;
        m[10] = (far + near) / (near - far);
        m[11] = -1.0f;
        m[14] = (2.0f * far * near) / (near - far);
        return m;
    }

    private static float[] makeInfiniteFarVanillaPerspective(float fovYRadians, float aspect, float near) {
        float f = 1.0f / (float) Math.tan(fovYRadians * 0.5);
        float[] m = new float[16];
        m[0] = f / aspect;
        m[5] = f;
        m[10] = -1.0f;
        m[11] = -1.0f;
        m[14] = -2.0f * near;
        return m;
    }

    private static float[] makeRotatedViewMatrix(float yawRad, float pitchRad) {
        double cy = Math.cos(yawRad);
        double sy = Math.sin(yawRad);
        double cp = Math.cos(pitchRad);
        double sp = Math.sin(pitchRad);

        // Forward = (sy * cp, sp, -cy * cp), Right = (cy, 0, sy), Up = cross(Right, Forward)
        double rx = cy, ry = 0.0, rz = sy;
        double fx = sy * cp, fy = sp, fz = -cy * cp;
        double ux = ry * fz - rz * fy;
        double uy = rz * fx - rx * fz;
        double uz = rx * fy - ry * fx;

        return new float[]{
            (float) rx, (float) ux, (float) -fx, 0.0f,
            (float) ry, (float) uy, (float) -fy, 0.0f,
            (float) rz, (float) uz, (float) -fz, 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f
        };
    }

    private static float transformAndGetNdcZ(float[] m, float x, float y, float z, float w) {
        float clipZ = m[2] * x + m[6] * y + m[10] * z + m[14] * w;
        float clipW = m[3] * x + m[7] * y + m[11] * z + m[15] * w;
        return clipZ / clipW;
    }

    private static void transformPoint(float[] m, float x, float y, float z, float w, float[] out4) {
        out4[0] = m[0] * x + m[4] * y + m[8] * z + m[12] * w;
        out4[1] = m[1] * x + m[5] * y + m[9] * z + m[13] * w;
        out4[2] = m[2] * x + m[6] * y + m[10] * z + m[14] * w;
        out4[3] = m[3] * x + m[7] * y + m[11] * z + m[15] * w;
    }

    @Test
    void buildReversedZProjectionMapsNearToOneAndFarToZero() {
        float near = 0.05f;
        float far = 1024.0f;
        float[] vanilla = makeVanillaPerspective((float) Math.toRadians(70.0), 16.0f / 9.0f, near, far);
        float[] rev = new float[16];

        ReversedZMath.buildReversedZProjection(vanilla, rev);

        assertEquals(1.0f, transformAndGetNdcZ(rev, 0.0f, 0.0f, -near, 1.0f), 1e-5f);
        assertEquals(0.0f, transformAndGetNdcZ(rev, 0.0f, 0.0f, -far, 1.0f), 1e-5f);

        float midZ = -2.0f;
        float vanNdcZ = transformAndGetNdcZ(vanilla, 0.0f, 0.0f, midZ, 1.0f);
        float revNdcZ = transformAndGetNdcZ(rev, 0.0f, 0.0f, midZ, 1.0f);
        assertEquals(0.5f * (1.0f - vanNdcZ), revNdcZ, 1e-5f);

        // In-place safety
        float[] copy = vanilla.clone();
        ReversedZMath.buildReversedZProjection(copy, copy);
        assertArrayEquals(rev, copy, 1e-6f);
    }

    @Test
    void multiplyAndInvertMat4RoundtripAndAliasing() {
        float[] a = {
            1, 0, 0, 0,
            0, 2, 0, 0,
            0, 0, 3, 0,
            4, 5, 6, 1
        };
        float[] b = {
            0, 1, 0, 0,
            -1, 0, 0, 0,
            0, 0, 1, 0,
            2, -3, 1, 1
        };
        float[] prod = new float[16];
        ReversedZMath.multiplyMat4(a, b, prod);

        float[] inv = new float[16];
        assertTrue(ReversedZMath.invertMat4(prod, inv));

        float[] identity = new float[16];
        ReversedZMath.multiplyMat4(prod, inv, identity);
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                float expected = (c == r) ? 1.0f : 0.0f;
                assertEquals(expected, identity[c * 4 + r], 1e-5f);
            }
        }

        // In-place invert and multiply aliasing
        float[] alias = prod.clone();
        assertTrue(ReversedZMath.invertMat4(alias, alias));
        assertArrayEquals(inv, alias, 1e-5f);

        float[] aliasMul = prod.clone();
        ReversedZMath.multiplyMat4(aliasMul, inv, aliasMul);
        assertArrayEquals(identity, aliasMul, 1e-5f);
    }

    @Test
    void singularMatrixReturnsFalseWithoutMutatingOutput() {
        float[] singular = new float[16];
        float[] out = {9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9};
        assertFalse(ReversedZMath.invertMat4(singular, out));
        for (float v : out) {
            assertEquals(9.0f, v);
        }
    }

    @Test
    void depthConversionsAndClamping() {
        assertEquals(1.0f, ReversedZMath.vanillaDepthToReversedZ(0.0f), 1e-6f);
        assertEquals(0.0f, ReversedZMath.vanillaDepthToReversedZ(1.0f), 1e-6f);
        assertEquals(0.25f, ReversedZMath.reversedZToVanillaDepth(0.75f), 1e-6f);
        assertEquals(0.0f, ReversedZMath.reversedZToVanillaDepth(1.5f), 1e-6f);
        assertEquals(1.0f, ReversedZMath.reversedZToVanillaDepth(-0.5f), 1e-6f);
        assertEquals(0.0f, ReversedZMath.vanillaDepthToReversedZ(2.0f), 1e-6f);
        assertEquals(1.0f, ReversedZMath.vanillaDepthToReversedZ(-1.0f), 1e-6f);
    }

    @Test
    void finiteFarDepthWritebackMatchesVanillaAcrossRotatedViewAndOffAxisPoints() {
        float fov = (float) Math.toRadians(70.0);
        float aspect = 854.0f / 480.0f;
        float zNear = 0.05f;
        float zFar = 768.0f;

        float[] vanillaProj = makeVanillaPerspective(fov, aspect, zNear, zFar);
        float[] revProj = new float[16];
        ReversedZMath.buildReversedZProjection(vanillaProj, revProj);

        float[] view = makeRotatedViewMatrix(0.62f, -0.31f);
        float[] viewT = {
            view[0], view[4], view[8], 0.0f,
            view[1], view[5], view[9], 0.0f,
            view[2], view[6], view[10], 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f
        };
        float[] vanViewProj = new float[16];
        float[] revViewProj = new float[16];
        ReversedZMath.multiplyMat4(vanillaProj, view, vanViewProj);
        ReversedZMath.multiplyMat4(revProj, view, revViewProj);

        float[] viewDepths = {-0.05f, -0.1f, -0.5f, -2.0f, -16.0f, -64.0f, -256.0f, -768.0f};
        float[] worldPt = new float[4];
        for (float vz : viewDepths) {
            float vx = 0.35f * Math.abs(vz);
            float vy = -0.25f * Math.abs(vz);
            transformPoint(viewT, vx, vy, vz, 1.0f, worldPt);

            float vanNdcZ = transformAndGetNdcZ(vanViewProj, worldPt[0], worldPt[1], worldPt[2], 1.0f);
            float revNdcZ = transformAndGetNdcZ(revViewProj, worldPt[0], worldPt[1], worldPt[2], 1.0f);

            float expectedVanillaDepth = 0.5f * vanNdcZ + 0.5f;
            float actualWritebackDepth = ReversedZMath.reversedZToVanillaDepth(revNdcZ);
            assertEquals(expectedVanillaDepth, actualWritebackDepth, 1e-6f, "Mismatch at view z=" + vz);
        }
    }

    @Test
    void infiniteFarDepthWritebackMatchesVanillaAcrossWideDepthRange() {
        float fov = (float) Math.toRadians(70.0);
        float aspect = 854.0f / 480.0f;
        float zNear = 0.05f;

        float[] vanillaProj = makeInfiniteFarVanillaPerspective(fov, aspect, zNear);
        float[] revProj = new float[16];
        ReversedZMath.buildReversedZProjection(vanillaProj, revProj);

        float[] view = makeRotatedViewMatrix(-0.85f, 0.42f);
        float[] viewT = {
            view[0], view[4], view[8], 0.0f,
            view[1], view[5], view[9], 0.0f,
            view[2], view[6], view[10], 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f
        };
        float[] vanViewProj = new float[16];
        float[] revViewProj = new float[16];
        ReversedZMath.multiplyMat4(vanillaProj, view, vanViewProj);
        ReversedZMath.multiplyMat4(revProj, view, revViewProj);

        float[] viewDepths = {-0.05f, -0.25f, -1.0f, -10.0f, -128.0f, -1000.0f, -5000.0f, -10000.0f};
        float[] worldPt = new float[4];
        for (float vz : viewDepths) {
            float vx = -0.3f * Math.abs(vz);
            float vy = 0.2f * Math.abs(vz);
            transformPoint(viewT, vx, vy, vz, 1.0f, worldPt);

            float vanNdcZ = transformAndGetNdcZ(vanViewProj, worldPt[0], worldPt[1], worldPt[2], 1.0f);
            float revNdcZ = transformAndGetNdcZ(revViewProj, worldPt[0], worldPt[1], worldPt[2], 1.0f);

            float expectedVanillaDepth = 0.5f * vanNdcZ + 0.5f;
            float actualWritebackDepth = ReversedZMath.reversedZToVanillaDepth(revNdcZ);
            assertEquals(expectedVanillaDepth, actualWritebackDepth, 1e-6f, "Infinite-far mismatch at view z=" + vz);
        }
    }

    @Test
    void extremeNarrowAndWideFovInversionRoundtripAndUnprojectionAccuracy() {
        float[] fovsDeg = {5.0f, 150.0f};
        float aspect = 854.0f / 480.0f;
        float zNear = 0.05f;
        float zFar = 768.0f;
        float[] view = makeRotatedViewMatrix(0.45f, -0.22f);
        float[] viewT = {
            view[0], view[4], view[8], 0.0f,
            view[1], view[5], view[9], 0.0f,
            view[2], view[6], view[10], 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f
        };

        for (float fovDeg : fovsDeg) {
            float[] vanillaProj = makeVanillaPerspective((float) Math.toRadians(fovDeg), aspect, zNear, zFar);
            float[] revProj = new float[16];
            ReversedZMath.buildReversedZProjection(vanillaProj, revProj);

            float[] viewProj = new float[16];
            ReversedZMath.multiplyMat4(revProj, view, viewProj);

            float[] inv = new float[16];
            assertTrue(ReversedZMath.invertMat4(viewProj, inv), "Inversion failed for FOV=" + fovDeg);

            float[] identity = new float[16];
            ReversedZMath.multiplyMat4(viewProj, inv, identity);
            for (int c = 0; c < 4; c++) {
                for (int r = 0; r < 4; r++) {
                    float expected = (c == r) ? 1.0f : 0.0f;
                    assertEquals(expected, identity[c * 4 + r], 1e-4f, "FOV=" + fovDeg + " cell (" + r + "," + c + ")");
                }
            }

            // World unprojection accuracy
            float[] worldPt = new float[4];
            transformPoint(viewT, 0.5f, -0.3f, -12.0f, 1.0f, worldPt);

            float[] clip = new float[4];
            transformPoint(viewProj, worldPt[0], worldPt[1], worldPt[2], 1.0f, clip);
            float ndcX = clip[0] / clip[3];
            float ndcY = clip[1] / clip[3];
            float ndcZ = clip[2] / clip[3];

            float[] unproj = new float[4];
            transformPoint(inv, ndcX, ndcY, ndcZ, 1.0f, unproj);
            assertEquals(worldPt[0], unproj[0] / unproj[3], 1e-3f);
            assertEquals(worldPt[1], unproj[1] / unproj[3], 1e-3f);
            assertEquals(worldPt[2], unproj[2] / unproj[3], 1e-3f);
        }
    }

    @Test
    void nonFiniteAndZeroMatricesReturnFalseWithoutMutatingOutputEvenWhenAliased() {
        assertFalse(ReversedZMath.isFiniteMat4(null));
        assertFalse(ReversedZMath.isFiniteMat4(new float[15]));

        float[] zeroFovProj = makeVanillaPerspective(0.0f, 854.0f / 480.0f, 0.05f, 768.0f);
        assertTrue(Float.isInfinite(zeroFovProj[0]) && Float.isInfinite(zeroFovProj[5]));
        assertFalse(ReversedZMath.isFiniteMat4(zeroFovProj));

        float[] sentinel = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        assertFalse(ReversedZMath.invertMat4(zeroFovProj, sentinel));
        for (int i = 0; i < 16; i++) {
            assertEquals(i + 1.0f, sentinel[i]);
        }

        float[] aliasedZeroFov = zeroFovProj.clone();
        assertFalse(ReversedZMath.invertMat4(aliasedZeroFov, aliasedZeroFov));
        assertArrayEquals(zeroFovProj, aliasedZeroFov);

        float[] nanMat = new float[16];
        nanMat[0] = 1.0f;
        nanMat[5] = Float.NaN;
        nanMat[10] = 1.0f;
        nanMat[15] = 1.0f;
        assertFalse(ReversedZMath.isFiniteMat4(nanMat));
        float[] aliasedNan = nanMat.clone();
        assertFalse(ReversedZMath.invertMat4(aliasedNan, aliasedNan));
        assertTrue(Float.isNaN(aliasedNan[5]));
        assertEquals(1.0f, aliasedNan[0]);

        float[] zeroMat = new float[16];
        assertTrue(ReversedZMath.isFiniteMat4(zeroMat));
        assertFalse(ReversedZMath.invertMat4(zeroMat, zeroMat));
        assertArrayEquals(new float[16], zeroMat);
    }
}
