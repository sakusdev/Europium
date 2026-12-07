package org.sakus.europium.pipeline.shadow;

import org.sakus.europium.pipeline.section.CameraRelativeFrameState;

/**
 * Pure-Java orthographic sun shadow cascade matrix builder & static SM cache invalidation controller
 * (SPEC §6 Pass 5b: redraw static non-full-block/leaf SM only on >= 0.25 deg sun angle change,
 * texel-snapped origin shift, or in-range section dirtiness).
 */
public final class ShadowCascadeState {
    public static final float DEFAULT_ORTHO_HALF_EXTENT = 48.0f;
    public static final float DEFAULT_DEPTH_RANGE = 160.0f;
    public static final double SUN_ANGLE_THRESHOLD_COS = Math.cos(Math.toRadians(0.25));

    private final float[] lightViewProj = new float[16];
    private float orthoHalfExtent = DEFAULT_ORTHO_HALF_EXTENT;
    private float depthRange = DEFAULT_DEPTH_RANGE;

    private boolean staticSmValid;
    private float cachedSunX;
    private float cachedSunY;
    private float cachedSunZ;
    private long cachedSnapX = Long.MIN_VALUE;
    private long cachedSnapY = Long.MIN_VALUE;
    private long cachedSnapZ = Long.MIN_VALUE;
    private int cachedShadowRes = -1;

    public void setOrthoHalfExtent(float halfExtent) {
        if (Float.isFinite(halfExtent) && halfExtent >= 8.0f) {
            this.orthoHalfExtent = halfExtent;
            this.staticSmValid = false;
        }
    }

    public float orthoHalfExtent() {
        return orthoHalfExtent;
    }

    public void invalidateStaticCache() {
        this.staticSmValid = false;
    }

    /**
     * Recomputes texel-snapped camera-relative orthographic Reversed-Z {@code lightViewProj} and returns
     * whether the static non-full-block/leaf shadow map layer must be re-rendered this frame.
     */
    public boolean updateForFrame(
        CameraRelativeFrameState frameState,
        int shadowRes,
        boolean inRangeSectionDirty
    ) {
        float sx = frameState.sunDirX();
        float sy = frameState.sunDirY();
        float sz = frameState.sunDirZ();
        double len = Math.sqrt((double) sx * sx + (double) sy * sy + (double) sz * sz);
        if (len < 1e-5) {
            sx = 0.0f;
            sy = 1.0f;
            sz = 0.0f;
        } else {
            sx = (float) (sx / len);
            sy = (float) (sy / len);
            sz = (float) (sz / len);
        }

        // Light forward travels opposite sun direction (from sun toward scene)
        double fx = -sx;
        double fy = -sy;
        double fz = -sz;

        double ux = 0.0;
        double uy = Math.abs(fy) > 0.98 ? 0.0 : 1.0;
        double uz = Math.abs(fy) > 0.98 ? 1.0 : 0.0;

        double rx = fy * uz - fz * uy;
        double ry = fz * ux - fx * uz;
        double rz = fx * uy - fy * ux;
        double rLen = Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rLen < 1e-6) {
            rx = 1.0;
            ry = 0.0;
            rz = 0.0;
        } else {
            rx /= rLen;
            ry /= rLen;
            rz /= rLen;
        }

        double cuX = ry * fz - rz * fy;
        double cuY = rz * fx - rx * fz;
        double cuZ = rx * fy - ry * fx;

        double worldCamX = frameState.camBlockX() + (double) frameState.camFracX();
        double worldCamY = frameState.camBlockY() + (double) frameState.camFracY();
        double worldCamZ = frameState.camBlockZ() + (double) frameState.camFracZ();

        double texelSize = (2.0 * orthoHalfExtent) / Math.max(shadowRes, 1);
        double projR = worldCamX * rx + worldCamY * ry + worldCamZ * rz;
        double projU = worldCamX * cuX + worldCamY * cuY + worldCamZ * cuZ;
        double projF = worldCamX * fx + worldCamY * fy + worldCamZ * fz;

        long snapR = Math.round(projR / texelSize);
        long snapU = Math.round(projU / texelSize);
        long snapF = Math.round(projF / 16.0);

        double snappedR = snapR * texelSize;
        double snappedU = snapU * texelSize;
        double snappedF = projF;

        double snapWorldX = snappedR * rx + snappedU * cuX + snappedF * fx;
        double snapWorldY = snappedR * ry + snappedU * cuY + snappedF * fy;
        double snapWorldZ = snappedR * rz + snappedU * cuZ + snappedF * fz;

        float centerRelX = (float) (snapWorldX - worldCamX);
        float centerRelY = (float) (snapWorldY - worldCamY);
        float centerRelZ = (float) (snapWorldZ - worldCamZ);

        // Orthographic Reversed-Z [0, 1] matrix (closest to sun = 1.0, farthest = 0.0)
        float invH = 1.0f / orthoHalfExtent;
        float invZ = 1.0f / (2.0f * depthRange);

        // View row 0 = side, row 1 = camUp, row 2 = -forward (pointing toward sun)
        float zAxisX = (float) -fx;
        float zAxisY = (float) -fy;
        float zAxisZ = (float) -fz;

        float tx = -(float) (centerRelX * rx + centerRelY * ry + centerRelZ * rz) * invH;
        float ty = -(float) (centerRelX * cuX + centerRelY * cuY + centerRelZ * cuZ) * invH;
        float tz = -(centerRelX * zAxisX + centerRelY * zAxisY + centerRelZ * zAxisZ) * invZ + 0.5f;

        // Column-major 4x4: M[col*4 + row]
        lightViewProj[0] = (float) rx * invH;
        lightViewProj[1] = (float) cuX * invH;
        lightViewProj[2] = zAxisX * invZ;
        lightViewProj[3] = 0.0f;

        lightViewProj[4] = (float) ry * invH;
        lightViewProj[5] = (float) cuY * invH;
        lightViewProj[6] = zAxisY * invZ;
        lightViewProj[7] = 0.0f;

        lightViewProj[8] = (float) rz * invH;
        lightViewProj[9] = (float) cuZ * invH;
        lightViewProj[10] = zAxisZ * invZ;
        lightViewProj[11] = 0.0f;

        lightViewProj[12] = tx;
        lightViewProj[13] = ty;
        lightViewProj[14] = tz;
        lightViewProj[15] = 1.0f;

        double sunDot = (double) sx * cachedSunX + (double) sy * cachedSunY + (double) sz * cachedSunZ;
        boolean sunMoved = sunDot < SUN_ANGLE_THRESHOLD_COS;
        boolean originShifted = snapR != cachedSnapX || snapU != cachedSnapY || snapF != cachedSnapZ;
        boolean resChanged = shadowRes != cachedShadowRes;

        boolean redrawStatic = !staticSmValid || inRangeSectionDirty || sunMoved || originShifted || resChanged;
        if (redrawStatic) {
            cachedSunX = sx;
            cachedSunY = sy;
            cachedSunZ = sz;
            cachedSnapX = snapR;
            cachedSnapY = snapU;
            cachedSnapZ = snapF;
            cachedShadowRes = shadowRes;
            staticSmValid = true;
        }
        return redrawStatic;
    }

    public float[] lightViewProj16() {
        return lightViewProj;
    }

    public boolean isStaticSmValid() {
        return staticSmValid;
    }
}
