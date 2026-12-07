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

    public InterceptingVertexConsumer(DynamicVertexRing targetRing) {
        this.targetRing = targetRing;
    }

    public void configureFrame(double camX, double camY, double camZ, int materialId) {
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.activeMaterialId = materialId;
        this.vertInQuad = 0;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        int i = vertInQuad;
        quadX[i] = (float) ((double) x - camX);
        quadY[i] = (float) ((double) y - camY);
        quadZ[i] = (float) ((double) z - camZ);
        quadU[i] = 0.0f;
        quadV[i] = 0.0f;
        vertInQuad = i + 1;
        if (vertInQuad == 4) {
            flushQuad();
        }
        return this;
    }

    @Override
    public VertexConsumer setColor(int r, int g, int b, int a) {
        this.colorAbgr = ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF);
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        if (vertInQuad > 0 && vertInQuad <= 4) {
            quadU[vertInQuad - 1] = u;
            quadV[vertInQuad - 1] = v;
        }
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        this.lightPacked = ((v & 0xFF) << 16) | (u & 0xFF);
        return this;
    }

    @Override
    public VertexConsumer setNormal(float nx, float ny, float nz) {
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        return this;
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
