package com.irisoptimize.coregl.math;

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

    private static float transformAndGetNdcZ(float[] m, float x, float y, float z, float w) {
        float clipZ = m[2] * x + m[6] * y + m[10] * z + m[14] * w;
        float clipW = m[3] * x + m[7] * y + m[11] * z + m[15] * w;
        return clipZ / clipW;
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
}
