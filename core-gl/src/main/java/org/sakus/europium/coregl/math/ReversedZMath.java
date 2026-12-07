package org.sakus.europium.coregl.math;

/**
 * Zero-allocation column-major {@code float[16]} matrix and depth conversion utilities for Reversed-Z
 * ({@code glClipControl(GL_LOWER_LEFT, GL_ZERO_TO_ONE)}, Near = 1.0, Far = 0.0).
 *
 * <p>Column-major layout: element at {@code (row, col)} resides at {@code m[col * 4 + row]}.
 */
public final class ReversedZMath {
    private static final double SINGULAR_DET_EPSILON = 1e-30;

    private ReversedZMath() {
    }

    /**
     * Returns {@code true} iff {@code m != null && m.length >= 16} and all 16 elements are finite.
     */
    public static boolean isFiniteMat4(float[] m) {
        if (m == null || m.length < 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite(m[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Converts a standard OpenGL {@code [-1, 1]} NDC projection matrix into a Reversed-Z {@code [0, 1]}
     * projection matrix by replacing row 2 with {@code 0.5 * (row3 - row2)}.
     *
     * <p>Safe when {@code outRevProj16 == vanillaProj16}.
     */
    public static void buildReversedZProjection(float[] vanillaProj16, float[] outRevProj16) {
        validateMat16(vanillaProj16, "vanillaProj16");
        validateMat16(outRevProj16, "outRevProj16");

        for (int col = 0; col < 4; col++) {
            int base = col << 2;
            float r0 = vanillaProj16[base];
            float r1 = vanillaProj16[base + 1];
            float r2 = vanillaProj16[base + 2];
            float r3 = vanillaProj16[base + 3];

            outRevProj16[base] = r0;
            outRevProj16[base + 1] = r1;
            outRevProj16[base + 2] = 0.5f * (r3 - r2);
            outRevProj16[base + 3] = r3;
        }
    }

    /**
     * Multiplies two column-major 4x4 matrices: {@code out = a * b}.
     *
     * <p>Safe when {@code out} aliases {@code a} or {@code b}.
     */
    public static void multiplyMat4(float[] a, float[] b, float[] out) {
        validateMat16(a, "a");
        validateMat16(b, "b");
        validateMat16(out, "out");

        float a00 = a[0], a10 = a[1], a20 = a[2], a30 = a[3];
        float a01 = a[4], a11 = a[5], a21 = a[6], a31 = a[7];
        float a02 = a[8], a12 = a[9], a22 = a[10], a32 = a[11];
        float a03 = a[12], a13 = a[13], a23 = a[14], a33 = a[15];

        float b00 = b[0], b10 = b[1], b20 = b[2], b30 = b[3];
        float b01 = b[4], b11 = b[5], b21 = b[6], b31 = b[7];
        float b02 = b[8], b12 = b[9], b22 = b[10], b32 = b[11];
        float b03 = b[12], b13 = b[13], b23 = b[14], b33 = b[15];

        out[0] = a00 * b00 + a01 * b10 + a02 * b20 + a03 * b30;
        out[1] = a10 * b00 + a11 * b10 + a12 * b20 + a13 * b30;
        out[2] = a20 * b00 + a21 * b10 + a22 * b20 + a23 * b30;
        out[3] = a30 * b00 + a31 * b10 + a32 * b20 + a33 * b30;

        out[4] = a00 * b01 + a01 * b11 + a02 * b21 + a03 * b31;
        out[5] = a10 * b01 + a11 * b11 + a12 * b21 + a13 * b31;
        out[6] = a20 * b01 + a21 * b11 + a22 * b21 + a23 * b31;
        out[7] = a30 * b01 + a31 * b11 + a32 * b21 + a33 * b31;

        out[8] = a00 * b02 + a01 * b12 + a02 * b22 + a03 * b32;
        out[9] = a10 * b02 + a11 * b12 + a12 * b22 + a13 * b32;
        out[10] = a20 * b02 + a21 * b12 + a22 * b22 + a23 * b32;
        out[11] = a30 * b02 + a31 * b12 + a32 * b22 + a33 * b32;

        out[12] = a00 * b03 + a01 * b13 + a02 * b23 + a03 * b33;
        out[13] = a10 * b03 + a11 * b13 + a12 * b23 + a13 * b33;
        out[14] = a20 * b03 + a21 * b13 + a22 * b23 + a23 * b33;
        out[15] = a30 * b03 + a31 * b13 + a32 * b23 + a33 * b33;
    }

    /**
     * Inverts a column-major 4x4 matrix into {@code out} using {@code double}-precision determinant
     * and cofactor arithmetic with zero heap allocations.
     *
     * <p>Safe when {@code out == m}.
     *
     * @return {@code true} if invertible and finite, {@code false} if singular or non-finite (leaves {@code out} untouched).
     */
    public static boolean invertMat4(float[] m, float[] out) {
        if (!isFiniteMat4(m)) {
            return false;
        }
        validateMat16(out, "out");

        double m00 = m[0], m01 = m[1], m02 = m[2], m03 = m[3];
        double m10 = m[4], m11 = m[5], m12 = m[6], m13 = m[7];
        double m20 = m[8], m21 = m[9], m22 = m[10], m23 = m[11];
        double m30 = m[12], m31 = m[13], m32 = m[14], m33 = m[15];

        double b00 = m00 * m11 - m01 * m10;
        double b01 = m00 * m12 - m02 * m10;
        double b02 = m00 * m13 - m03 * m10;
        double b03 = m01 * m12 - m02 * m11;
        double b04 = m01 * m13 - m03 * m11;
        double b05 = m02 * m13 - m03 * m12;
        double b06 = m20 * m31 - m21 * m30;
        double b07 = m20 * m32 - m22 * m30;
        double b08 = m20 * m33 - m23 * m30;
        double b09 = m21 * m32 - m22 * m31;
        double b10 = m21 * m33 - m23 * m31;
        double b11 = m22 * m33 - m23 * m32;

        double det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;
        if (!Double.isFinite(det) || Math.abs(det) <= SINGULAR_DET_EPSILON) {
            return false;
        }
        double invDet = 1.0 / det;

        float r0 = (float) ((m11 * b11 - m12 * b10 + m13 * b09) * invDet);
        float r1 = (float) ((-m01 * b11 + m02 * b10 - m03 * b09) * invDet);
        float r2 = (float) ((m31 * b05 - m32 * b04 + m33 * b03) * invDet);
        float r3 = (float) ((-m21 * b05 + m22 * b04 - m23 * b03) * invDet);
        float r4 = (float) ((-m10 * b11 + m12 * b08 - m13 * b07) * invDet);
        float r5 = (float) ((m00 * b11 - m02 * b08 + m03 * b07) * invDet);
        float r6 = (float) ((-m30 * b05 + m32 * b02 - m33 * b01) * invDet);
        float r7 = (float) ((m20 * b05 - m22 * b02 + m23 * b01) * invDet);
        float r8 = (float) ((m10 * b10 - m11 * b08 + m13 * b06) * invDet);
        float r9 = (float) ((-m00 * b10 + m01 * b08 - m03 * b06) * invDet);
        float r10 = (float) ((m30 * b04 - m31 * b02 + m33 * b00) * invDet);
        float r11 = (float) ((-m20 * b04 + m21 * b02 - m23 * b00) * invDet);
        float r12 = (float) ((-m10 * b09 + m11 * b07 - m12 * b06) * invDet);
        float r13 = (float) ((m00 * b09 - m01 * b07 + m02 * b06) * invDet);
        float r14 = (float) ((-m30 * b03 + m31 * b01 - m32 * b00) * invDet);
        float r15 = (float) ((m20 * b03 - m21 * b01 + m22 * b00) * invDet);

        if (!Float.isFinite(r0) || !Float.isFinite(r1) || !Float.isFinite(r2) || !Float.isFinite(r3)
            || !Float.isFinite(r4) || !Float.isFinite(r5) || !Float.isFinite(r6) || !Float.isFinite(r7)
            || !Float.isFinite(r8) || !Float.isFinite(r9) || !Float.isFinite(r10) || !Float.isFinite(r11)
            || !Float.isFinite(r12) || !Float.isFinite(r13) || !Float.isFinite(r14) || !Float.isFinite(r15)) {
            return false;
        }

        out[0] = r0;
        out[1] = r1;
        out[2] = r2;
        out[3] = r3;
        out[4] = r4;
        out[5] = r5;
        out[6] = r6;
        out[7] = r7;
        out[8] = r8;
        out[9] = r9;
        out[10] = r10;
        out[11] = r11;
        out[12] = r12;
        out[13] = r13;
        out[14] = r14;
        out[15] = r15;
        return true;
    }

    /**
     * Converts a Reversed-Z depth sample ({@code 1.0 = near, 0.0 = far}) to vanilla depth ({@code 0.0 = near, 1.0 = far}).
     */
    public static float reversedZToVanillaDepth(float revZ) {
        return clamp01(1.0f - revZ);
    }

    /**
     * Converts a vanilla depth sample ({@code 0.0 = near, 1.0 = far}) to Reversed-Z depth ({@code 1.0 = near, 0.0 = far}).
     */
    public static float vanillaDepthToReversedZ(float vanillaDepth) {
        return clamp01(1.0f - vanillaDepth);
    }

    private static float clamp01(float value) {
        if (value <= 0.0f) {
            return 0.0f;
        }
        if (value >= 1.0f) {
            return 1.0f;
        }
        return value;
    }

    private static void validateMat16(float[] m, String name) {
        if (m == null || m.length < 16) {
            throw new IllegalArgumentException(name + " must have length >= 16");
        }
    }
}
