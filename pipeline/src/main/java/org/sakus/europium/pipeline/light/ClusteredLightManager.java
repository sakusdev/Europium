package org.sakus.europium.pipeline.light;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Zero-allocation Clustered Shading light pool manager (16x9x24 frustum grid, SPEC §6 Pass 5a).
 *
 * <pre>
 * Layout in LightClusterBuffer (std430):
 *   uvec4 header (16B): x=lightCount, y=gridX(16), z=gridY(9), w=gridZ(24)
 *   PointLight lights[MAX_LIGHTS] (256 * 32B = 8192B):
 *     vec4 posRadius;      // xyz=camera-relative pos, w=radius
 *     vec4 colorIntensity; // rgb=color, w=intensity
 *   uint clusterCounts[3456] (13824B)
 *   uint clusterLightIndices[3456 * 32] (442368B)
 * </pre>
 */
public final class ClusteredLightManager implements AutoCloseable {
    public static final int GRID_X = 16;
    public static final int GRID_Y = 9;
    public static final int GRID_Z = 24;
    public static final int CLUSTER_COUNT = GRID_X * GRID_Y * GRID_Z; // 3456
    public static final int MAX_LIGHTS = 256;
    public static final int MAX_LIGHTS_PER_CLUSTER = 32;

    public static final int POINT_LIGHT_STRIDE_BYTES = 32;
    public static final long OFFSET_HEADER = 0L;
    public static final long OFFSET_LIGHTS = 16L;
    public static final long OFFSET_CLUSTER_COUNTS = OFFSET_LIGHTS + (long) MAX_LIGHTS * POINT_LIGHT_STRIDE_BYTES;
    public static final long OFFSET_CLUSTER_INDICES = OFFSET_CLUSTER_COUNTS + (long) CLUSTER_COUNT * 4L;
    public static final long TOTAL_BUFFER_BYTES =
        OFFSET_CLUSTER_INDICES + (long) CLUSTER_COUNT * MAX_LIGHTS_PER_CLUSTER * 4L;

    private final long stagingScratchPtr;
    private int lightCount;
    private boolean dirty = true;
    private boolean closed;

    public ClusteredLightManager() {
        long lightStagingBytes = OFFSET_LIGHTS + (long) MAX_LIGHTS * POINT_LIGHT_STRIDE_BYTES;
        this.stagingScratchPtr = MemoryUtil.nmemCalloc(1L, lightStagingBytes);
        MemoryUtil.memPutInt(stagingScratchPtr, 0);
        MemoryUtil.memPutInt(stagingScratchPtr + 4L, GRID_X);
        MemoryUtil.memPutInt(stagingScratchPtr + 8L, GRID_Y);
        MemoryUtil.memPutInt(stagingScratchPtr + 12L, GRID_Z);
    }

    public void beginFrameLights() {
        ensureOpen();
        if (this.lightCount != 0) {
            this.dirty = true;
        }
        this.lightCount = 0;
        MemoryUtil.memPutInt(stagingScratchPtr, 0);
    }

    public boolean addPointLight(
        float camRelX,
        float camRelY,
        float camRelZ,
        float radius,
        float r,
        float g,
        float b,
        float intensity
    ) {
        ensureOpen();
        if (lightCount >= MAX_LIGHTS || radius <= 0.0f || intensity <= 0.0f) {
            return false;
        }
        long base = stagingScratchPtr + OFFSET_LIGHTS + (long) lightCount * POINT_LIGHT_STRIDE_BYTES;
        MemoryUtil.memPutFloat(base, camRelX);
        MemoryUtil.memPutFloat(base + 4L, camRelY);
        MemoryUtil.memPutFloat(base + 8L, camRelZ);
        MemoryUtil.memPutFloat(base + 12L, radius);
        MemoryUtil.memPutFloat(base + 16L, r);
        MemoryUtil.memPutFloat(base + 20L, g);
        MemoryUtil.memPutFloat(base + 24L, b);
        MemoryUtil.memPutFloat(base + 28L, intensity);
        lightCount++;
        MemoryUtil.memPutInt(stagingScratchPtr, lightCount);
        dirty = true;
        return true;
    }

    public int lightCount() {
        return lightCount;
    }

    public long queueDirtyUpload(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer lightClusterGpuBuf,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        ensureOpen();
        if (!dirty && lightCount == 0) {
            return 0L;
        }
        long uploadBytes = OFFSET_LIGHTS + (long) lightCount * POINT_LIGHT_STRIDE_BYTES;
        stagingRing.allocate((int) uploadBytes, 16, allocScratch);
        MemoryUtil.memCopy(stagingScratchPtr, allocScratch.writePtr, uploadBytes);
        dmaTransfer.queueCopy(allocScratch.bufferOffset, lightClusterGpuBuf, 0L, uploadBytes);
        dirty = false;
        return uploadBytes;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("ClusteredLightManager is closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            MemoryUtil.nmemFree(stagingScratchPtr);
        }
    }
}
