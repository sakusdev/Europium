package org.sakus.europium.pipeline.ui;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Instanced MSDF (Multi-Channel Signed Distance Field) glyph batcher (SPEC §4.6).
 *
 * <pre>
 * 32B per glyph:
 *   vec4 screenRect; // x, y, width, height in pixels
 *   vec4 uvAndColor; // x=u0, y=v0, z=u1, w=v1 (plus packed RGBA in float bits? No -> separate 48B or pack u0v0/u1v1 as unorm16!)
 * </pre>
 * Actual 32B layout:
 * <pre>
 *   float x, y, w, h;        // 16B
 *   uint uvMinPacked;        // [v0:16][u0:16] unorm16
 *   uint uvMaxPacked;        // [v1:16][u1:16] unorm16
 *   uint colorAbgr;          // RGBA8
 *   uint flagsAndPxRange;    // pxRange (8.8 fixed) | flags
 * </pre>
 */
public final class MsdfTextBatchRenderer implements AutoCloseable {
    public static final int GLYPH_STRIDE_BYTES = 32;

    private long scratchPtr;
    private int capacityGlyphs;
    private int glyphCount;
    private float pxRange = 4.0f;
    private boolean closed;

    public MsdfTextBatchRenderer(int initialCapacityGlyphs) {
        this.capacityGlyphs = Math.max(256, initialCapacityGlyphs);
        this.scratchPtr = MemoryUtil.nmemCalloc(this.capacityGlyphs, GLYPH_STRIDE_BYTES);
    }

    public void beginFrame() {
        ensureOpen();
        glyphCount = 0;
    }

    public void setPxRange(float pxRange) {
        this.pxRange = Math.max(1.0f, pxRange);
    }

    public float pxRange() {
        return pxRange;
    }

    public void addGlyph(
        float x, float y, float w, float h,
        float u0, float v0, float u1, float v1,
        int colorRgba8,
        int flags
    ) {
        ensureOpen();
        ensureCapacity(glyphCount + 1);
        long addr = scratchPtr + (long) glyphCount * GLYPH_STRIDE_BYTES;
        MemoryUtil.memPutFloat(addr, x);
        MemoryUtil.memPutFloat(addr + 4L, y);
        MemoryUtil.memPutFloat(addr + 8L, w);
        MemoryUtil.memPutFloat(addr + 12L, h);
        MemoryUtil.memPutInt(addr + 16L, packUnorm16Pair(u0, v0));
        MemoryUtil.memPutInt(addr + 20L, packUnorm16Pair(u1, v1));
        MemoryUtil.memPutInt(addr + 24L, colorRgba8);
        int fixedRange = Math.max(1, Math.min(65535, Math.round(pxRange * 256.0f)));
        MemoryUtil.memPutInt(addr + 28L, ((flags & 0xFFFF) << 16) | fixedRange);
        glyphCount++;
    }

    public int glyphCount() {
        return glyphCount;
    }

    public long syncToGpu(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer gpuBuffer,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        ensureOpen();
        if (glyphCount <= 0) {
            return 0L;
        }
        long bytes = (long) glyphCount * GLYPH_STRIDE_BYTES;
        stagingRing.allocate((int) bytes, 16, allocScratch);
        MemoryUtil.memCopy(scratchPtr, allocScratch.writePtr, bytes);
        dmaTransfer.queueCopy(allocScratch.bufferOffset, gpuBuffer, 0L, bytes);
        return bytes;
    }

    public long requiredBufferBytes() {
        return Math.max(1024L, (long) glyphCount * GLYPH_STRIDE_BYTES);
    }

    private static int packUnorm16Pair(float a, float b) {
        int ia = Math.max(0, Math.min(65535, Math.round(a * 65535.0f)));
        int ib = Math.max(0, Math.min(65535, Math.round(b * 65535.0f)));
        return (ib << 16) | ia;
    }

    private void ensureCapacity(int req) {
        if (req <= capacityGlyphs) {
            return;
        }
        capacityGlyphs = Math.max(req, capacityGlyphs * 2);
        scratchPtr = MemoryUtil.nmemRealloc(scratchPtr, (long) capacityGlyphs * GLYPH_STRIDE_BYTES);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("MsdfTextBatchRenderer is closed");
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
