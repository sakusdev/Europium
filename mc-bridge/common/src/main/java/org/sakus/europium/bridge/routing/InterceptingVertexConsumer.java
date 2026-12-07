package org.sakus.europium.bridge.routing;

import org.sakus.europium.pipeline.layer3.DynamicVertexRing;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Zero-allocation {@link VertexConsumer} adapter capturing Layer 3 dynamic vertices in camera-relative
 * FP32 coordinates directly via {@code double} subtraction (SPEC C5 + §4.4).
 */
public final class InterceptingVertexConsumer implements VertexConsumer {
    private final DynamicVertexRing targetRing;
    private double camX;
    private double camY;
    private double camZ;
    private int activeMaterialId;

    private final float[] quadX = new float[4];
    private final float[] quadY = new float[4];
    private final float[] quadZ = new float[4];
    private final float[] quadU = new float[4];
    private final float[] quadV = new float[4];
    private int vertInQuad;

    private int colorAbgr = 0xFFFFFFFF;
    private int lightPacked = 0x00F000F0;
    private float nx = 0.0f;
    private float ny = 1.0f;
    private float nz = 0.0f;
    private boolean hasDefaultColor;
    private int defaultR = 255;
    private int defaultG = 255;
    private int defaultB = 255;
    private int defaultA = 255;

    public InterceptingVertexConsumer(DynamicVertexRing targetRing) {
        this.targetRing = targetRing;
    }

    public void configureFrame(double camX, double camY, double camZ, int materialId) {
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.activeMaterialId = materialId;
        this.vertInQuad = 0;
        this.hasDefaultColor = false;
    }

    @Override
    public VertexConsumer vertex(double x, double y, double z) {
        int i = vertInQuad;
        if (i >= 4) {
            i = 0;
            vertInQuad = 0;
        }
        quadX[i] = (float) (x - camX);
        quadY[i] = (float) (y - camY);
        quadZ[i] = (float) (z - camZ);
        quadU[i] = 0.0f;
        quadV[i] = 0.0f;
        if (hasDefaultColor) {
            color(defaultR, defaultG, defaultB, defaultA);
        }
        return this;
    }

    @Override
    public VertexConsumer color(int r, int g, int b, int a) {
        this.colorAbgr = ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF);
        return this;
    }

    @Override
    public VertexConsumer uv(float u, float v) {
        int idx = Math.max(0, Math.min(3, vertInQuad));
        quadU[idx] = u;
        quadV[idx] = v;
        return this;
    }

    @Override
    public VertexConsumer overlayCoords(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer uv2(int u, int v) {
        this.lightPacked = ((v & 0xFF) << 16) | (u & 0xFF);
        return this;
    }

    @Override
    public VertexConsumer normal(float nx, float ny, float nz) {
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        return this;
    }

    @Override
    public void endVertex() {
        vertInQuad++;
        if (vertInQuad == 4) {
            flushQuad();
        }
    }

    @Override
    public void defaultColor(int r, int g, int b, int a) {
        this.hasDefaultColor = true;
        this.defaultR = r;
        this.defaultG = g;
        this.defaultB = b;
        this.defaultA = a;
    }

    @Override
    public void unsetDefaultColor() {
        this.hasDefaultColor = false;
    }

    private void flushQuad() {
        vertInQuad = 0;
        if (targetRing == null) {
            return;
        }
        targetRing.appendTriangleCamRel(
            quadX[0], quadY[0], quadZ[0], quadU[0], quadV[0],
            quadX[1], quadY[1], quadZ[1], quadU[1], quadV[1],
            quadX[2], quadY[2], quadZ[2], quadU[2], quadV[2],
            activeMaterialId, colorAbgr, lightPacked, nx, ny, nz
        );
        targetRing.appendTriangleCamRel(
            quadX[0], quadY[0], quadZ[0], quadU[0], quadV[0],
            quadX[2], quadY[2], quadZ[2], quadU[2], quadV[2],
            quadX[3], quadY[3], quadZ[3], quadU[3], quadV[3],
            activeMaterialId, colorAbgr, lightPacked, nx, ny, nz
        );
    }
}
