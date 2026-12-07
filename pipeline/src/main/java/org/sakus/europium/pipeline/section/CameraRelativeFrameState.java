package org.sakus.europium.pipeline.section;

import org.sakus.europium.coregl.layout.FrameUboLayout;
import org.sakus.europium.coregl.math.ReversedZMath;

/**
 * Zero-allocation C5 camera-relative frame state and Reversed-Z matrix builder (SPEC §2.2 + C5 + §7.3).
 *
 * <p>Computes exact integer block coordinates {@code camBlock = floor(cam)}, fractional offset
 * {@code camFrac = float(cam - camBlock)}, and {@code camDeltaToPrev = float(currCam - prevCam)}
 * via {@code double} arithmetic before narrowing to FP32, then builds Reversed-Z projection,
 * {@code currViewProj}, {@code prevViewProj}, and {@code invCurrViewProj} into pre-allocated arrays.
 */
public final class CameraRelativeFrameState {
    private final float[] vanillaProj = new float[16];
    private final float[] revProj = new float[16];
    private final float[] currView = new float[16];
    private final float[] prevView = new float[16];
    private final float[] currViewProj = new float[16];
    private final float[] prevViewProj = new float[16];
    private final float[] invCurrViewProj = new float[16];

    // Pre-allocated candidate scratch buffers for atomic, zero-allocation tryUpdateFromMatrices
    private final float[] candidateRevProj = new float[16];
    private final float[] candidateCurrViewProj = new float[16];
    private final float[] candidatePrevViewProj = new float[16];
    private final float[] candidateInvCurrViewProj = new float[16];

    private int camBlockX;
    private int camBlockY;
    private int camBlockZ;
    private float camFracX;
    private float camFracY;
    private float camFracZ;
    private float camDeltaToPrevX;
    private float camDeltaToPrevY;
    private float camDeltaToPrevZ;

    private float sunDirX = 0.35f;
    private float sunDirY = 0.85f;
    private float sunDirZ = 0.39f;
    private float sunIntensity = 1.0f;

    private float jitterX;
    private float jitterY;
    private float screenWidth = 1.0f;
    private float screenHeight = 1.0f;
    private int currTick;
    private float partialTick;
    private float drsScale = 1.0f;
    private int frameIndex;

    public CameraRelativeFrameState() {
        setIdentity(vanillaProj);
        setIdentity(revProj);
        setIdentity(currView);
        setIdentity(prevView);
        setIdentity(currViewProj);
        setIdentity(prevViewProj);
        setIdentity(invCurrViewProj);
    }

    /**
     * Updates integer/fractional camera origin and {@code camDeltaToPrev = float(currCam - prevCam)}.
     */
    public void updateCameraPosition(
        double camX,
        double camY,
        double camZ,
        double prevCamX,
        double prevCamY,
        double prevCamZ
    ) {
        double bx = Math.floor(camX);
        double by = Math.floor(camY);
        double bz = Math.floor(camZ);
        this.camBlockX = (int) bx;
        this.camBlockY = (int) by;
        this.camBlockZ = (int) bz;
        this.camFracX = (float) (camX - bx);
        this.camFracY = (float) (camY - by);
        this.camFracZ = (float) (camZ - bz);
        this.camDeltaToPrevX = (float) (camX - prevCamX);
        this.camDeltaToPrevY = (float) (camY - prevCamY);
        this.camDeltaToPrevZ = (float) (camZ - prevCamZ);
    }

    /**
     * Atomically validates and updates camera coordinates and Reversed-Z matrices from caller-supplied
     * column-major 4x4 camera-origin matrices without heap allocation.
     *
     * @return {@code true} if all inputs and resulting matrices are finite and {@code currViewProj} is
     * invertible; {@code false} otherwise (leaving all prior valid frame state untouched).
     */
    public boolean tryUpdateFromMatrices(
        double camX,
        double camY,
        double camZ,
        double prevCamX,
        double prevCamY,
        double prevCamZ,
        float[] currView16,
        float[] prevView16,
        float[] vanillaProj16
    ) {
        if (!Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)
            || !Double.isFinite(prevCamX) || !Double.isFinite(prevCamY) || !Double.isFinite(prevCamZ)
            || !ReversedZMath.isFiniteMat4(currView16)
            || !ReversedZMath.isFiniteMat4(prevView16)
            || !ReversedZMath.isFiniteMat4(vanillaProj16)) {
            return false;
        }

        ReversedZMath.buildReversedZProjection(vanillaProj16, candidateRevProj);
        ReversedZMath.multiplyMat4(candidateRevProj, currView16, candidateCurrViewProj);
        ReversedZMath.multiplyMat4(candidateRevProj, prevView16, candidatePrevViewProj);
        if (!ReversedZMath.isFiniteMat4(candidatePrevViewProj)
            || !ReversedZMath.invertMat4(candidateCurrViewProj, candidateInvCurrViewProj)) {
            return false;
        }

        updateCameraPosition(camX, camY, camZ, prevCamX, prevCamY, prevCamZ);
        System.arraycopy(vanillaProj16, 0, vanillaProj, 0, 16);
        System.arraycopy(candidateRevProj, 0, revProj, 0, 16);
        System.arraycopy(currView16, 0, currView, 0, 16);
        System.arraycopy(prevView16, 0, prevView, 0, 16);
        System.arraycopy(candidateCurrViewProj, 0, currViewProj, 0, 16);
        System.arraycopy(candidatePrevViewProj, 0, prevViewProj, 0, 16);
        System.arraycopy(candidateInvCurrViewProj, 0, invCurrViewProj, 0, 16);
        return true;
    }

    /**
     * Updates camera coordinates and builds Reversed-Z {@code currViewProj}, {@code prevViewProj},
     * and {@code invCurrViewProj} from caller-supplied column-major 4x4 camera-origin matrices.
     */
    public void updateFromMatrices(
        double camX,
        double camY,
        double camZ,
        double prevCamX,
        double prevCamY,
        double prevCamZ,
        float[] currView16,
        float[] prevView16,
        float[] vanillaProj16
    ) {
        if (!tryUpdateFromMatrices(
            camX,
            camY,
            camZ,
            prevCamX,
            prevCamY,
            prevCamZ,
            currView16,
            prevView16,
            vanillaProj16
        )) {
            throw new IllegalStateException("Singular or non-finite currViewProj matrix cannot be inverted");
        }
    }

    /**
     * Convenience zero-allocation update constructing a camera-origin look-at view matrix and
     * Reversed-Z perspective projection matrix without external math dependencies.
     */
    public void updateLookAtPerspective(
        double camX,
        double camY,
        double camZ,
        double prevCamX,
        double prevCamY,
        double prevCamZ,
        float lookDirX,
        float lookDirY,
        float lookDirZ,
        float upX,
        float upY,
        float upZ,
        float fovYRadians,
        float aspect,
        float nearPlane,
        float farPlane
    ) {
        System.arraycopy(currView, 0, prevView, 0, 16);
        buildLookDirectionViewMatrix(lookDirX, lookDirY, lookDirZ, upX, upY, upZ, currView);
        if (frameIndex == 0) {
            System.arraycopy(currView, 0, prevView, 0, 16);
        }
        buildVanillaPerspectiveMatrix(fovYRadians, aspect, nearPlane, farPlane, vanillaProj);
        updateCameraPosition(camX, camY, camZ, prevCamX, prevCamY, prevCamZ);

        ReversedZMath.buildReversedZProjection(vanillaProj, revProj);
        ReversedZMath.multiplyMat4(revProj, currView, currViewProj);
        ReversedZMath.multiplyMat4(revProj, prevView, prevViewProj);
        if (!ReversedZMath.invertMat4(currViewProj, invCurrViewProj)) {
            throw new IllegalStateException("Singular currViewProj matrix cannot be inverted");
        }
    }

    public void setLightingAndTiming(
        float sunDirX,
        float sunDirY,
        float sunDirZ,
        float sunIntensity,
        float jitterX,
        float jitterY,
        float screenWidth,
        float screenHeight,
        int currTick,
        float partialTick,
        float drsScale,
        int frameIndex
    ) {
        float len = (float) Math.sqrt(sunDirX * sunDirX + sunDirY * sunDirY + sunDirZ * sunDirZ);
        if (len > 1e-6f) {
            float inv = 1.0f / len;
            this.sunDirX = sunDirX * inv;
            this.sunDirY = sunDirY * inv;
            this.sunDirZ = sunDirZ * inv;
        } else {
            this.sunDirX = 0.0f;
            this.sunDirY = 1.0f;
            this.sunDirZ = 0.0f;
        }
        this.sunIntensity = sunIntensity;
        this.jitterX = jitterX;
        this.jitterY = jitterY;
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.currTick = currTick;
        this.partialTick = partialTick;
        this.drsScale = drsScale;
        this.frameIndex = frameIndex;
    }

    /**
     * Writes the complete 288-byte {@code FrameUBO} directly to off-heap memory with zero allocations.
     */
    public void writeToFrameUbo(long uboBasePtr) {
        FrameUboLayout.writeMatrix(uboBasePtr, FrameUboLayout.OFFSET_CURR_VIEW_PROJ, currViewProj);
        FrameUboLayout.writeMatrix(uboBasePtr, FrameUboLayout.OFFSET_PREV_VIEW_PROJ, prevViewProj);
        FrameUboLayout.writeMatrix(uboBasePtr, FrameUboLayout.OFFSET_INV_CURR_VIEW_PROJ, invCurrViewProj);
        FrameUboLayout.writeCamBlock(uboBasePtr, camBlockX, camBlockY, camBlockZ);
        FrameUboLayout.writeCamFrac(uboBasePtr, camFracX, camFracY, camFracZ);
        FrameUboLayout.writeCamDeltaToPrev(uboBasePtr, camDeltaToPrevX, camDeltaToPrevY, camDeltaToPrevZ);
        FrameUboLayout.writeSunDirAndIntensity(uboBasePtr, sunDirX, sunDirY, sunDirZ, sunIntensity);
        FrameUboLayout.writeTimingAndViewport(
            uboBasePtr,
            currTick,
            partialTick,
            drsScale,
            frameIndex,
            jitterX,
            jitterY,
            screenWidth,
            screenHeight
        );
    }

    /**
     * Computes exact C5 camera-relative FP32 position for a section-local point:
     * {@code (secOrigin - camBlock) - camFrac + localPos}.
     */
    public void relativizeSectionPoint(
        int secOriginX,
        int secOriginY,
        int secOriginZ,
        float localX,
        float localY,
        float localZ,
        float[] outRel3
    ) {
        outRel3[0] = (float) (secOriginX - camBlockX) - camFracX + localX;
        outRel3[1] = (float) (secOriginY - camBlockY) - camFracY + localY;
        outRel3[2] = (float) (secOriginZ - camBlockZ) - camFracZ + localZ;
    }

    public static void buildVanillaPerspectiveMatrix(
        float fovYRadians,
        float aspect,
        float nearPlane,
        float farPlane,
        float[] out16
    ) {
        float f = 1.0f / (float) Math.tan(fovYRadians * 0.5);
        for (int i = 0; i < 16; i++) {
            out16[i] = 0.0f;
        }
        out16[0] = f / aspect;
        out16[5] = f;
        out16[10] = (farPlane + nearPlane) / (nearPlane - farPlane);
        out16[11] = -1.0f;
        out16[14] = (2.0f * farPlane * nearPlane) / (nearPlane - farPlane);
    }

    public static void buildLookDirectionViewMatrix(
        float forwardX,
        float forwardY,
        float forwardZ,
        float upX,
        float upY,
        float upZ,
        float[] out16
    ) {
        float fLen = (float) Math.sqrt(forwardX * forwardX + forwardY * forwardY + forwardZ * forwardZ);
        float fx = forwardX / fLen;
        float fy = forwardY / fLen;
        float fz = forwardZ / fLen;

        // s = normalize(cross(f, up))
        float sx = fy * upZ - fz * upY;
        float sy = fz * upX - fx * upZ;
        float sz = fx * upY - fy * upX;
        float sLen = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        sx /= sLen;
        sy /= sLen;
        sz /= sLen;

        // u = cross(s, f)
        float ux = sy * fz - sz * fy;
        float uy = sz * fx - sx * fz;
        float uz = sx * fy - sy * fx;

        // Camera sits at origin in camera-relative space (translation column = 0)
        out16[0] = sx;
        out16[1] = ux;
        out16[2] = -fx;
        out16[3] = 0.0f;

        out16[4] = sy;
        out16[5] = uy;
        out16[6] = -fy;
        out16[7] = 0.0f;

        out16[8] = sz;
        out16[9] = uz;
        out16[10] = -fz;
        out16[11] = 0.0f;

        out16[12] = 0.0f;
        out16[13] = 0.0f;
        out16[14] = 0.0f;
        out16[15] = 1.0f;
    }

    private static void setIdentity(float[] m) {
        for (int i = 0; i < 16; i++) {
            m[i] = 0.0f;
        }
        m[0] = 1.0f;
        m[5] = 1.0f;
        m[10] = 1.0f;
        m[15] = 1.0f;
    }

    public int camBlockX() {
        return camBlockX;
    }

    public int camBlockY() {
        return camBlockY;
    }

    public int camBlockZ() {
        return camBlockZ;
    }

    public float camFracX() {
        return camFracX;
    }

    public float camFracY() {
        return camFracY;
    }

    public float camFracZ() {
        return camFracZ;
    }

    public float camDeltaToPrevX() {
        return camDeltaToPrevX;
    }

    public float camDeltaToPrevY() {
        return camDeltaToPrevY;
    }

    public float camDeltaToPrevZ() {
        return camDeltaToPrevZ;
    }

    public float[] currViewProj() {
        return currViewProj;
    }

    public float[] prevViewProj() {
        return prevViewProj;
    }

    public float[] invCurrViewProj() {
        return invCurrViewProj;
    }

    public float sunDirX() {
        return sunDirX;
    }

    public float sunDirY() {
        return sunDirY;
    }

    public float sunDirZ() {
        return sunDirZ;
    }

    public float sunIntensity() {
        return sunIntensity;
    }
}
