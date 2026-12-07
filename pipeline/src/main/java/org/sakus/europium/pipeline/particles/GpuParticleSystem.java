package org.sakus.europium.pipeline.particles;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Pure-Java GPU particle simulator manager (SPEC §4.6: 48B Particle SSBO + SolidMask collision).
 *
 * <pre>
 * Layout (48B std430):
 *   vec4 posAge;     // xyz = camera-relative position, w = current age (seconds)
 *   vec4 velMaxAge;  // xyz = velocity (m/s), w = maxAge (> 0 alive, <= 0 dead)
 *   uvec4 meta;      // x = materialId, y = colorAbgr, z = lightPacked, w = flags (bit 0 = gravity, bit 1 = bounce)
 * </pre>
 */
public final class GpuParticleSystem implements AutoCloseable {
    public static final int PARTICLE_STRIDE_BYTES = 48;
    public static final int DEFAULT_MAX_PARTICLES = 16_384;
    public static final int FLAG_GRAVITY = 1;
    public static final int FLAG_COLLIDE = 1 << 1;

    private final int maxParticles;
    private final long pendingSpawnPtr;
    private int pendingSpawnCount;
    private int writeCursor;
    private boolean resetRequested = true;
    private boolean closed;

    public GpuParticleSystem(int maxParticles) {
        this.maxParticles = Math.max(256, maxParticles);
        this.pendingSpawnPtr = MemoryUtil.nmemCalloc(this.maxParticles, PARTICLE_STRIDE_BYTES);
    }

    public int maxParticles() {
        return maxParticles;
    }

    public int pendingSpawnCount() {
        return pendingSpawnCount;
    }

    public int activeCursor() {
        return writeCursor;
    }

    public void emitParticle(
        float camRelX, float camRelY, float camRelZ,
        float velX, float velY, float velZ,
        float maxAgeSeconds,
        int materialId,
        int colorAbgr,
        int lightPacked,
        int flags
    ) {
        ensureOpen();
        if (pendingSpawnCount >= maxParticles || maxAgeSeconds <= 0.0f) {
            return;
        }
        long addr = pendingSpawnPtr + (long) pendingSpawnCount * PARTICLE_STRIDE_BYTES;
        MemoryUtil.memPutFloat(addr, camRelX);
        MemoryUtil.memPutFloat(addr + 4L, camRelY);
        MemoryUtil.memPutFloat(addr + 8L, camRelZ);
        MemoryUtil.memPutFloat(addr + 12L, 0.0f);
        MemoryUtil.memPutFloat(addr + 16L, velX);
        MemoryUtil.memPutFloat(addr + 20L, velY);
        MemoryUtil.memPutFloat(addr + 24L, velZ);
        MemoryUtil.memPutFloat(addr + 28L, maxAgeSeconds);
        MemoryUtil.memPutInt(addr + 32L, materialId);
        MemoryUtil.memPutInt(addr + 36L, colorAbgr);
        MemoryUtil.memPutInt(addr + 40L, lightPacked);
        MemoryUtil.memPutInt(addr + 44L, flags);
        pendingSpawnCount++;
    }

    public void clearAll() {
        ensureOpen();
        pendingSpawnCount = 0;
        writeCursor = 0;
        resetRequested = true;
    }

    public boolean consumeResetRequested() {
        boolean r = resetRequested;
        resetRequested = false;
        return r;
    }

    public long queueSpawnsToGpu(
        ExplicitFlushRingBuffer stagingRing,
        StagingDmaTransfer dmaTransfer,
        GlBuffer particleGpuBuffer,
        ExplicitFlushRingBuffer.Allocation allocScratch
    ) {
        ensureOpen();
        if (pendingSpawnCount <= 0) {
            return 0L;
        }
        int count = pendingSpawnCount;
        int startIdx = writeCursor;
        int firstPart = Math.min(count, maxParticles - startIdx);
        long bytes1 = (long) firstPart * PARTICLE_STRIDE_BYTES;
        stagingRing.allocate((int) bytes1, 16, allocScratch);
        MemoryUtil.memCopy(pendingSpawnPtr, allocScratch.writePtr, bytes1);
        dmaTransfer.queueCopy(allocScratch.bufferOffset, particleGpuBuffer, (long) startIdx * PARTICLE_STRIDE_BYTES, bytes1);

        long totalBytes = bytes1;
        int rem = count - firstPart;
        if (rem > 0) {
            long bytes2 = (long) rem * PARTICLE_STRIDE_BYTES;
            stagingRing.allocate((int) bytes2, 16, allocScratch);
            MemoryUtil.memCopy(pendingSpawnPtr + bytes1, allocScratch.writePtr, bytes2);
            dmaTransfer.queueCopy(allocScratch.bufferOffset, particleGpuBuffer, 0L, bytes2);
            totalBytes += bytes2;
        }
        writeCursor = (startIdx + count) % maxParticles;
        pendingSpawnCount = 0;
        return totalBytes;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GpuParticleSystem is closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            MemoryUtil.nmemFree(pendingSpawnPtr);
        }
    }
}
