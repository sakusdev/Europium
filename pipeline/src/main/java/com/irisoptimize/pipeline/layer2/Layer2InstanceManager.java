package com.irisoptimize.pipeline.layer2;

import com.irisoptimize.coregl.GlOptionalCapabilities;
import com.irisoptimize.coregl.buffer.ExplicitFlushRingBuffer;
import com.irisoptimize.coregl.buffer.StagingDmaTransfer;
import com.irisoptimize.coregl.dsa.GlBuffer;
import com.irisoptimize.coregl.layout.KineticInstanceLayout;
import com.irisoptimize.coregl.layout.PoseTransformLayout;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;

/**
 * Pure-Java Layer 2 baked geometry manager (entities, block entities, Create contraptions).
 *
 * <p>Builds 128-triangle meshlets with bounding spheres + Normal Cones (SPEC §4.4), stores 96B
 * {@link PoseTransformLayout} poses and 64B {@link KineticInstanceLayout} kinetic parameters, and
 * probes optional {@code GL_EXT_mesh_shader}/{@code GL_NV_mesh_shader} with MDI fallback.
 */
public final class Layer2InstanceManager implements AutoCloseable {
    public static final int MAX_TRIS_PER_MESHLET = 128;
    public static final int VERTEX_STRIDE_BYTES = 32;  // vec4 posU + vec4 normalV
    public static final int MESHLET_STRIDE_BYTES = 32; // vec4 sphere + vec4 coneAxisCutoff
    public static final int INSTANCE_STRIDE_BYTES = 32; // uvec4 (firstTri, triCount, poseId, materialId), uvec4 (lightPacked, kineticId, meshletStart, meshletCount)
    public static final int RAW_ATLAS_MATERIAL_ID = 0xFFFFFFFF;

    private long vertexPtr;
    private int vertexCap;
    private int vertexCount;

    private long meshletPtr;
    private int meshletCap;
    private int meshletCount;

    private long posePtr;
    private int poseCap;
    private int poseCount;

    private long kineticPtr;
    private int kineticCap;
    private int kineticCount;

    private long instancePtr;
    private int instanceCap;
    private int instanceCount;

    private boolean meshShaderSupported;
    private boolean meshShaderPreferred = true;
    private boolean geometryDirty = true;
    private boolean instancesDirty = true;
    private boolean closed;

    public Layer2InstanceManager(int initialVertices, int initialInstances) {
        this.vertexCap = Math.max(768, initialVertices);
        this.vertexPtr = MemoryUtil.nmemCalloc(this.vertexCap, VERTEX_STRIDE_BYTES);
        this.meshletCap = Math.max(64, (this.vertexCap / (3 * MAX_TRIS_PER_MESHLET)) + 16);
        this.meshletPtr = MemoryUtil.nmemCalloc(this.meshletCap, MESHLET_STRIDE_BYTES);
        this.poseCap = Math.max(64, initialInstances);
        this.posePtr = MemoryUtil.nmemCalloc(this.poseCap, PoseTransformLayout.SIZE_BYTES);
        this.kineticCap = Math.max(64, initialInstances);
        this.kineticPtr = MemoryUtil.nmemCalloc(this.kineticCap, KineticInstanceLayout.SIZE_BYTES);
        this.instanceCap = Math.max(64, initialInstances);
        this.instancePtr = MemoryUtil.nmemCalloc(this.instanceCap, INSTANCE_STRIDE_BYTES);
    }

    public void probeCapabilities(GlOptionalCapabilities caps) {
        this.meshShaderSupported = caps != null && caps.hasAnyMeshShader();
    }

    public boolean isMeshShaderActive() {
        return meshShaderSupported && meshShaderPreferred;
    }

    public void setMeshShaderPreferred(boolean preferred) {
        this.meshShaderPreferred = preferred;
    }

    public int meshletCount() {
        return meshletCount;
    }

    public int vertexCount() {
        return vertexCount;
    }

    public int instanceCount() {
        return instanceCount;
    }

    public int poseCount() {
        return poseCount;
    }

    public int kineticCount() {
        return kineticCount;
    }

    public long requiredDirtyStagingBytes() {
        if ((!geometryDirty && !instancesDirty) || instanceCount <= 0) {
            return 0L;
        }
        long bytes = 0L;
        if (geometryDirty) {
            bytes += (long) vertexCount * VERTEX_STRIDE_BYTES;
            bytes += (long) meshletCount * MESHLET_STRIDE_BYTES;
        }
        if (instancesDirty) {
            bytes += (long) poseCount * PoseTransformLayout.SIZE_BYTES;
            bytes += (long) kineticCount * KineticInstanceLayout.SIZE_BYTES;
            bytes += (long) instanceCount * INSTANCE_STRIDE_BYTES;
        }
        return bytes;
    }

    /**
     * Registers a static baked triangle model ({@code triCount * 3} vertices in SoA/interleaved float[])
     * and splits it into &lt;= 128-triangle meshlets with bounding spheres and conservative Normal Cones.
     *
     * @param xyzUvNorm8 packed 8 floats per vertex: x, y, z, u, nx, ny, nz, v
     * @return packed handle {@code (meshletStart << 16) | meshletCount} along with {@code firstVertex}
     */
    public BakedModelHandle registerBakedTriangles(float[] xyzUvNorm8, int vertexTotal) {
        ensureOpen();
        if (vertexTotal <= 0 || vertexTotal % 3 != 0 || xyzUvNorm8.length < vertexTotal * 8) {
            throw new IllegalArgumentException("Expected multiple of 3 vertices with 8 floats/vert");
        }
        int totalTris = vertexTotal / 3;
        int firstVert = this.vertexCount;
        ensureVertexCapacity(firstVert + vertexTotal);

        for (int v = 0; v < vertexTotal; v++) {
            long addr = vertexPtr + (long) (firstVert + v) * VERTEX_STRIDE_BYTES;
            int src = v * 8;
            MemoryUtil.memPutFloat(addr, xyzUvNorm8[src]);
            MemoryUtil.memPutFloat(addr + 4L, xyzUvNorm8[src + 1]);
            MemoryUtil.memPutFloat(addr + 8L, xyzUvNorm8[src + 2]);
            MemoryUtil.memPutFloat(addr + 12L, xyzUvNorm8[src + 3]);
            MemoryUtil.memPutFloat(addr + 16L, xyzUvNorm8[src + 4]);
            MemoryUtil.memPutFloat(addr + 20L, xyzUvNorm8[src + 5]);
            MemoryUtil.memPutFloat(addr + 24L, xyzUvNorm8[src + 6]);
            MemoryUtil.memPutFloat(addr + 28L, xyzUvNorm8[src + 7]);
        }
        this.vertexCount = firstVert + vertexTotal;

        int firstMeshlet = this.meshletCount;
        int triCursor = 0;
        while (triCursor < totalTris) {
            int triSlice = Math.min(MAX_TRIS_PER_MESHLET, totalTris - triCursor);
            int vertStart = firstVert + triCursor * 3;
            int vertLen = triSlice * 3;
            appendMeshletMetadata(xyzUvNorm8, triCursor * 3, vertLen);
            triCursor += triSlice;
        }
        int mCount = this.meshletCount - firstMeshlet;
        this.geometryDirty = true;
        return new BakedModelHandle(firstVert, vertexTotal, firstMeshlet, mCount);
    }

    private void appendMeshletMetadata(float[] xyzUvNorm8, int startVertInArray, int vertLen) {
        ensureMeshletCapacity(meshletCount + 1);
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        double avgNx = 0.0, avgNy = 0.0, avgNz = 0.0;

        for (int i = 0; i < vertLen; i++) {
            int b = (startVertInArray + i) * 8;
            float x = xyzUvNorm8[b];
            float y = xyzUvNorm8[b + 1];
            float z = xyzUvNorm8[b + 2];
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
            avgNx += xyzUvNorm8[b + 4];
            avgNy += xyzUvNorm8[b + 5];
            avgNz += xyzUvNorm8[b + 6];
        }
        float cx = 0.5f * (minX + maxX);
        float cy = 0.5f * (minY + maxY);
        float cz = 0.5f * (minZ + maxZ);
        float rSq = 0.0f;
        for (int i = 0; i < vertLen; i++) {
            int b = (startVertInArray + i) * 8;
            float dx = xyzUvNorm8[b] - cx;
            float dy = xyzUvNorm8[b + 1] - cy;
            float dz = xyzUvNorm8[b + 2] - cz;
            rSq = Math.max(rSq, dx * dx + dy * dy + dz * dz);
        }
        float radius = (float) Math.sqrt(rSq);

        double nLen = Math.sqrt(avgNx * avgNx + avgNy * avgNy + avgNz * avgNz);
        float ax = 0.0f, ay = 1.0f, az = 0.0f;
        float cutoff = 1.0f; // >= 1.0 disables cone cull when normals cancel out
        if (nLen > 1e-5) {
            ax = (float) (avgNx / nLen);
            ay = (float) (avgNy / nLen);
            az = (float) (avgNz / nLen);
            double minDot = 1.0;
            for (int i = 0; i < vertLen; i += 3) {
                int b0 = (startVertInArray + i) * 8;
                int b1 = (startVertInArray + i + 1) * 8;
                int b2 = (startVertInArray + i + 2) * 8;
                float ex1 = xyzUvNorm8[b1] - xyzUvNorm8[b0];
                float ey1 = xyzUvNorm8[b1 + 1] - xyzUvNorm8[b0 + 1];
                float ez1 = xyzUvNorm8[b1 + 2] - xyzUvNorm8[b0 + 2];
                float ex2 = xyzUvNorm8[b2] - xyzUvNorm8[b0];
                float ey2 = xyzUvNorm8[b2 + 1] - xyzUvNorm8[b0 + 1];
                float ez2 = xyzUvNorm8[b2 + 2] - xyzUvNorm8[b0 + 2];
                double nx = ey1 * ez2 - ez1 * ey2;
                double ny = ez1 * ex2 - ex1 * ez2;
                double nz = ex1 * ey2 - ey1 * ex2;
                double tl = Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (tl > 1e-6) {
                    double dot = (nx / tl) * ax + (ny / tl) * ay + (nz / tl) * az;
                    minDot = Math.min(minDot, dot);
                }
            }
            if (minDot > 0.05) {
                double cosHalf = Math.max(0.0, Math.min(1.0, minDot));
                cutoff = (float) Math.sqrt(Math.max(0.0, 1.0 - cosHalf * cosHalf)) + 0.01f;
            }
        }

        long mAddr = meshletPtr + (long) meshletCount * MESHLET_STRIDE_BYTES;
        MemoryUtil.memPutFloat(mAddr, cx);
        MemoryUtil.memPutFloat(mAddr + 4L, cy);
        MemoryUtil.memPutFloat(mAddr + 8L, cz);
        MemoryUtil.memPutFloat(mAddr + 12L, radius);
        MemoryUtil.memPutFloat(mAddr + 16L, ax);
        MemoryUtil.memPutFloat(mAddr + 20L, ay);
        MemoryUtil.memPutFloat(mAddr + 24L, az);
        MemoryUtil.memPutFloat(mAddr + 28L, cutoff);
        meshletCount++;
    }

    public int allocatePoseTransform(
        float r0x, float r0y, float r0z, float r0w,
        float r1x, float r1y, float r1z, float r1w,
        float r2x, float r2y, float r2z, float r2w
    ) {
        ensureOpen();
        int id = poseCount++;
        ensurePoseCapacity(poseCount);
        long addr = posePtr + (long) id * PoseTransformLayout.SIZE_BYTES;
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_CURR_ROW0, r0x, r0y, r0z, r0w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_CURR_ROW1, r1x, r1y, r1z, r1w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_CURR_ROW2, r2x, r2y, r2z, r2w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_PREV_ROW0, r0x, r0y, r0z, r0w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_PREV_ROW1, r1x, r1y, r1z, r1w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_PREV_ROW2, r2x, r2y, r2z, r2w);
        instancesDirty = true;
        return id;
    }

    public void updatePoseTransform(
        int poseId,
        float prevR0x, float prevR0y, float prevR0z, float prevR0w,
        float prevR1x, float prevR1y, float prevR1z, float prevR1w,
        float prevR2x, float prevR2y, float prevR2z, float prevR2w,
        float r0x, float r0y, float r0z, float r0w,
        float r1x, float r1y, float r1z, float r1w,
        float r2x, float r2y, float r2z, float r2w
    ) {
        ensureOpen();
        if (poseId < 0 || poseId >= poseCount) {
            return;
        }
        long addr = posePtr + (long) poseId * PoseTransformLayout.SIZE_BYTES;
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_PREV_ROW0, prevR0x, prevR0y, prevR0z, prevR0w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_PREV_ROW1, prevR1x, prevR1y, prevR1z, prevR1w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_PREV_ROW2, prevR2x, prevR2y, prevR2z, prevR2w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_CURR_ROW0, r0x, r0y, r0z, r0w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_CURR_ROW1, r1x, r1y, r1z, r1w);
        PoseTransformLayout.writeRow(addr, PoseTransformLayout.OFFSET_CURR_ROW2, r2x, r2y, r2z, r2w);
        instancesDirty = true;
    }

    public int addKineticInstance(
        int poseIndex,
        int axisIndex,
        int baseTick,
        float angularVelocityRadPerTick,
        float basePhaseRad,
        float pivotX,
        float pivotY,
        float pivotZ,
        int materialId,
        int tintPacked,
        int lightPacked
    ) {
        float ax = axisIndex == 0 ? 1.0f : 0.0f;
        float ay = axisIndex == 1 ? 1.0f : 0.0f;
        float az = axisIndex == 2 ? 1.0f : 0.0f;
        return addKineticInstanceVec(
            poseIndex, ax, ay, az, baseTick, angularVelocityRadPerTick, basePhaseRad,
            pivotX, pivotY, pivotZ, materialId, tintPacked, lightPacked
        );
    }

    public int addKineticInstanceVec(
        int poseIndex,
        float ax,
        float ay,
        float az,
        int baseTick,
        float angularVelocityRadPerTick,
        float basePhaseRad,
        float pivotX,
        float pivotY,
        float pivotZ,
        int materialId,
        int tintPacked,
        int lightPacked
    ) {
        ensureOpen();
        int id = kineticCount++;
        ensureKineticCapacity(kineticCount);
        long addr = kineticPtr + (long) id * KineticInstanceLayout.SIZE_BYTES;
        KineticInstanceLayout.write(
            addr,
            pivotX,
            pivotY,
            pivotZ,
            0,
            ax,
            ay,
            az,
            angularVelocityRadPerTick,
            basePhaseRad,
            baseTick,
            angularVelocityRadPerTick,
            poseIndex,
            materialId,
            lightPacked,
            tintPacked
        );
        instancesDirty = true;
        return id;
    }

    public int addInstance(
        BakedModelHandle model,
        int poseId,
        int materialId,
        int lightPacked,
        int kineticIdPlusOne
    ) {
        ensureOpen();
        int idx = instanceCount++;
        ensureInstanceCapacity(instanceCount);
        long addr = instancePtr + (long) idx * INSTANCE_STRIDE_BYTES;
        MemoryUtil.memPutInt(addr, model.firstVertex());
        MemoryUtil.memPutInt(addr + 4L, model.vertexCount());
        MemoryUtil.memPutInt(addr + 8L, poseId);
        MemoryUtil.memPutInt(addr + 12L, materialId);
        MemoryUtil.memPutInt(addr + 16L, lightPacked);
        MemoryUtil.memPutInt(addr + 20L, kineticIdPlusOne);
        MemoryUtil.memPutInt(addr + 24L, model.firstMeshlet());
        MemoryUtil.memPutInt(addr + 28L, model.meshletCount());
        instancesDirty = true;
        return idx;
    }

    public void beginDynamicInstancesReset() {
        ensureOpen();
        instanceCount = 0;
        poseCount = 0;
        kineticCount = 0;
        instancesDirty = true;
    }

    public long syncToGpu(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer vertexGpu,
        GlBuffer meshletGpu,
        GlBuffer poseGpu,
        GlBuffer kineticGpu,
        GlBuffer instanceGpu,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        ensureOpen();
        if ((!geometryDirty && !instancesDirty) || instanceCount <= 0) {
            geometryDirty = false;
            instancesDirty = false;
            return 0L;
        }
        long bytes = 0L;
        if (geometryDirty) {
            bytes += uploadIfNonEmpty(stagingRing, dmaTransfer, vertexPtr, (long) vertexCount * VERTEX_STRIDE_BYTES, vertexGpu, allocScratch);
            bytes += uploadIfNonEmpty(stagingRing, dmaTransfer, meshletPtr, (long) meshletCount * MESHLET_STRIDE_BYTES, meshletGpu, allocScratch);
            geometryDirty = false;
        }
        if (instancesDirty) {
            bytes += uploadIfNonEmpty(stagingRing, dmaTransfer, posePtr, (long) poseCount * PoseTransformLayout.SIZE_BYTES, poseGpu, allocScratch);
            bytes += uploadIfNonEmpty(stagingRing, dmaTransfer, kineticPtr, (long) kineticCount * KineticInstanceLayout.SIZE_BYTES, kineticGpu, allocScratch);
            bytes += uploadIfNonEmpty(stagingRing, dmaTransfer, instancePtr, (long) instanceCount * INSTANCE_STRIDE_BYTES, instanceGpu, allocScratch);
            instancesDirty = false;
        }
        return bytes;
    }

    private static long uploadIfNonEmpty(
        ExplicitFlushRingBuffer ring,
        StagingDmaTransfer dma,
        long srcPtr,
        long bytes,
        GlBuffer gpuBuf,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        if (bytes <= 0L) {
            return 0L;
        }
        ring.allocate((int) bytes, 16, allocScratch);
        MemoryUtil.memCopy(srcPtr, allocScratch.writePtr, bytes);
        dma.queueCopy(allocScratch.bufferOffset, gpuBuf, 0L, bytes);
        return bytes;
    }

    public long requiredVertexBytes() {
        return Math.max(4096L, (long) vertexCount * VERTEX_STRIDE_BYTES);
    }

    public long requiredMeshletBytes() {
        return Math.max(1024L, (long) meshletCount * MESHLET_STRIDE_BYTES);
    }

    public long requiredPoseBytes() {
        return Math.max(1024L, (long) poseCount * PoseTransformLayout.SIZE_BYTES);
    }

    public long requiredKineticBytes() {
        return Math.max(1024L, (long) kineticCount * KineticInstanceLayout.SIZE_BYTES);
    }

    public long requiredInstanceBytes() {
        return Math.max(1024L, (long) instanceCount * INSTANCE_STRIDE_BYTES);
    }

    public long meshletPtrForTest() {
        return meshletPtr;
    }

    private void ensureVertexCapacity(int req) {
        if (req <= vertexCap) {
            return;
        }
        vertexCap = Math.max(req, vertexCap * 2);
        vertexPtr = MemoryUtil.nmemRealloc(vertexPtr, (long) vertexCap * VERTEX_STRIDE_BYTES);
    }

    private void ensureMeshletCapacity(int req) {
        if (req <= meshletCap) {
            return;
        }
        meshletCap = Math.max(req, meshletCap * 2);
        meshletPtr = MemoryUtil.nmemRealloc(meshletPtr, (long) meshletCap * MESHLET_STRIDE_BYTES);
    }

    private void ensurePoseCapacity(int req) {
        if (req <= poseCap) {
            return;
        }
        poseCap = Math.max(req, poseCap * 2);
        posePtr = MemoryUtil.nmemRealloc(posePtr, (long) poseCap * PoseTransformLayout.SIZE_BYTES);
    }

    private void ensureKineticCapacity(int req) {
        if (req <= kineticCap) {
            return;
        }
        kineticCap = Math.max(req, kineticCap * 2);
        kineticPtr = MemoryUtil.nmemRealloc(kineticPtr, (long) kineticCap * KineticInstanceLayout.SIZE_BYTES);
    }

    private void ensureInstanceCapacity(int req) {
        if (req <= instanceCap) {
            return;
        }
        instanceCap = Math.max(req, instanceCap * 2);
        instancePtr = MemoryUtil.nmemRealloc(instancePtr, (long) instanceCap * INSTANCE_STRIDE_BYTES);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Layer2InstanceManager is closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            if (vertexPtr != 0L) MemoryUtil.nmemFree(vertexPtr);
            if (meshletPtr != 0L) MemoryUtil.nmemFree(meshletPtr);
            if (posePtr != 0L) MemoryUtil.nmemFree(posePtr);
            if (kineticPtr != 0L) MemoryUtil.nmemFree(kineticPtr);
            if (instancePtr != 0L) MemoryUtil.nmemFree(instancePtr);
            vertexPtr = meshletPtr = posePtr = kineticPtr = instancePtr = 0L;
        }
    }

    public record BakedModelHandle(int firstVertex, int vertexCount, int firstMeshlet, int meshletCount) {
    }
}
