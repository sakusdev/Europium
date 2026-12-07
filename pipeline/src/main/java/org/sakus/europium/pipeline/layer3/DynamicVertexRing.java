package org.sakus.europium.pipeline.layer3;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Pure-Java Layer 3 dynamic per-frame camera-relative vertex ring buffer (SPEC §4.4 / C5).
 *
 * <p>32 bytes per vertex: {@code vec4 camRelPosU}, {@code vec4 normalV} or packed metadata in a
 * secondary cluster/draw table, avoiding Write-Combining CPU reads.
 */
public final class DynamicVertexRing implements AutoCloseable {
    public static final int VERTEX_STRIDE_BYTES = 32; // x,y,z,u, colorPackedBits, normalPackedBits, lightPackedBits, materialId

    private long scratchPtr;
    private int capacityVertices;
    private int vertexCount;
    private boolean closed;

    public DynamicVertexRing(int initialVertices) {
        this.capacityVertices = Math.max(1024, initialVertices);
        this.scratchPtr = MemoryUtil.nmemCalloc(this.capacityVertices, VERTEX_STRIDE_BYTES);
    }

    public void beginFrame() {
        ensureOpen();
        vertexCount = 0;
    }

    public void appendTriangleCamRel(
        float x0, float y0, float z0, float u0, float v0,
        float x1, float y1, float z1, float u1, float v1,
        float x2, float y2, float z2, float u2, float v2,
        int materialId,
        int colorAbgr,
        int lightPacked,
        float nx, float ny, float nz
    ) {
        ensureOpen();
        ensureCapacity(vertexCount + 3);
        int packedNorm = packOctSnorm16(nx, ny, nz);
        writeVertex(vertexCount++, x0, y0, z0, u0, v0, materialId, colorAbgr, lightPacked, packedNorm);
        writeVertex(vertexCount++, x1, y1, z1, u1, v1, materialId, colorAbgr, lightPacked, packedNorm);
        writeVertex(vertexCount++, x2, y2, z2, u2, v2, materialId, colorAbgr, lightPacked, packedNorm);
    }

    private void writeVertex(
        int idx,
        float x, float y, float z,
        float u, float v,
        int materialId,
        int colorAbgr,
        int lightPacked,
        int packedNorm
    ) {
        long addr = scratchPtr + (long) idx * VERTEX_STRIDE_BYTES;
        MemoryUtil.memPutFloat(addr, x);
        MemoryUtil.memPutFloat(addr + 4L, y);
        MemoryUtil.memPutFloat(addr + 8L, z);
        MemoryUtil.memPutInt(addr + 12L, packUnorm16Pair(u, v));
        MemoryUtil.memPutInt(addr + 16L, materialId);
        MemoryUtil.memPutInt(addr + 20L, colorAbgr);
        MemoryUtil.memPutInt(addr + 24L, lightPacked);
        MemoryUtil.memPutInt(addr + 28L, packedNorm);
    }

    public int vertexCount() {
        return vertexCount;
    }

    public long syncToGpu(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer gpuBuffer,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        ensureOpen();
        if (vertexCount <= 0) {
            return 0L;
        }
        long bytes = (long) vertexCount * VERTEX_STRIDE_BYTES;
        stagingRing.allocate((int) bytes, 16, allocScratch);
        MemoryUtil.memCopy(scratchPtr, allocScratch.writePtr, bytes);
        dmaTransfer.queueCopy(allocScratch.bufferOffset, gpuBuffer, 0L, bytes);
        return bytes;
    }

    public long requiredBufferBytes() {
        return Math.max(4096L, (long) vertexCount * VERTEX_STRIDE_BYTES);
    }

    private static int packUnorm16Pair(float u, float v) {
        int iu = Math.max(0, Math.min(65535, Math.round(u * 65535.0f)));
        int iv = Math.max(0, Math.min(65535, Math.round(v * 65535.0f)));
        return (iv << 16) | iu;
    }

    private static int packOctSnorm16(float nx, float ny, float nz) {
        float sum = Math.abs(nx) + Math.abs(ny) + Math.abs(nz);
        float px = sum > 1e-6f ? nx / sum : 0.0f;
        float py = sum > 1e-6f ? ny / sum : 0.0f;
        if (nz < 0.0f) {
            float ox = (1.0f - Math.abs(py)) * (px >= 0.0f ? 1.0f : -1.0f);
            float oy = (1.0f - Math.abs(px)) * (py >= 0.0f ? 1.0f : -1.0f);
            px = ox;
            py = oy;
        }
        int ix = Math.max(-32767, Math.min(32767, Math.round(px * 32767.0f))) & 0xFFFF;
        int iy = Math.max(-32767, Math.min(32767, Math.round(py * 32767.0f))) & 0xFFFF;
        return (iy << 16) | ix;
    }

    private void ensureCapacity(int req) {
        if (req <= capacityVertices) {
            return;
        }
        capacityVertices = Math.max(req, capacityVertices * 2);
        scratchPtr = MemoryUtil.nmemRealloc(scratchPtr, (long) capacityVertices * VERTEX_STRIDE_BYTES);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("DynamicVertexRing is closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            if (scratchPtr != 0L) {
                MemoryUtil.nmemFree(scratchPtr);
                scratchPtr = 0L;
            }
        }
    }
}
