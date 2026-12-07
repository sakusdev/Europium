package org.sakus.europium.coregl.buffer;

import org.sakus.europium.coregl.dsa.GlBuffer;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.IntConsumer;

/**
 * Triple-buffered explicit-flush persistent mapped staging pool for lock-free worker writes.
 *
 * <p>Worker threads claim slices using {@link #tryClaimSlice(int, int, Slice)}, copy off-heap data
 * directly into {@code slice.writePtr}, optionally enqueue completion metadata via
 * {@link #commitSlice(Slice, int, long, long)}, and release {@code inFlightWriters} in
 * {@link #finishWrite(Slice)} inside a {@code try/finally} block. Workers perform ZERO OpenGL calls
 * and ZERO CPU reads from Write-Combining memory.
 *
 * <p>On the render thread during Pass 1 (Frame Prologue), {@link #rotateAndFlushActiveSlot()} flips
 * {@code activeSlot}, waits for any GPU fence on the incoming slot, spins until all in-flight
 * writers on the retiring slot finish, and issues at most ONE {@code glFlushMappedNamedBufferRange}
 * over the contiguous written byte range.
 */
public final class WorkerStagingPool implements AutoCloseable {
    public static final int DEFAULT_FRAMES_IN_FLIGHT = 3;
    public static final long DEFAULT_SLOT_BYTES = 16L * 1024L * 1024L;
    public static final int STORAGE_FLAGS = GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT;
    public static final int MAP_FLAGS =
        GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT | GL30C.GL_MAP_FLUSH_EXPLICIT_BIT;

    private static final long FENCE_POLL_STEP_NS = 1_000_000L;
    private static final long MAX_FENCE_WAIT_NS = 5_000_000_000L;
    private static final AtomicLong NEXT_EPOCH = new AtomicLong(1L);

    /**
     * Caller-owned mutable slice descriptor populated by {@link #tryClaimSlice(int, int, Slice)}.
     */
    public static final class Slice {
        public int slot = -1;
        public long writePtr;
        public long bufferOffset;
        public int byteLength;
        public long epoch;
        public long slotCycle;
        private boolean activeWrite;

        public void clear() {
            this.slot = -1;
            this.writePtr = 0L;
            this.bufferOffset = 0L;
            this.byteLength = 0;
            this.epoch = 0L;
            this.slotCycle = 0L;
            this.activeWrite = false;
        }
    }

    /**
     * Reusable result struct describing the retired and flushed slot from {@link #rotateAndFlushActiveSlot()}.
     */
    public static final class FlushedSlot {
        public int slot;
        public long bufferOffset;
        public long byteLength;
        public boolean flushed;
        public long slotCycle;
    }

    /**
     * Lock-free completion descriptor published by {@link #commitSlice(Slice, int, long, long)}.
     */
    public static final class CompletionRecord {
        public final int slot;
        public final long srcBufferOffset;
        public final int byteLength;
        public final int dstTargetToken;
        public final long dstOffset;
        public final long completionToken;
        public final long slotCycle;
        public final long epoch;

        public CompletionRecord(
            int slot,
            long srcBufferOffset,
            int byteLength,
            int dstTargetToken,
            long dstOffset,
            long completionToken,
            long slotCycle,
            long epoch
        ) {
            this.slot = slot;
            this.srcBufferOffset = srcBufferOffset;
            this.byteLength = byteLength;
            this.dstTargetToken = dstTargetToken;
            this.dstOffset = dstOffset;
            this.completionToken = completionToken;
            this.slotCycle = slotCycle;
            this.epoch = epoch;
        }
    }

    /**
     * Pure CPU ring-slot coordination and lock-free slice math (testable without an OpenGL context).
     */
    public static final class SlotRingMath {
        private final long slotCapacityBytes;
        private final int framesInFlight;
        private final long totalCapacityBytes;
        private final long mappedBasePtr;
        private final long epoch;

        private volatile int activeSlot;
        private volatile boolean closed;

        private final AtomicInteger[] inFlightWriters;
        private final AtomicLong[] bumpCursors;
        private final AtomicLongArray slotCycles;
        private final ConcurrentLinkedQueue<CompletionRecord> completionQueue = new ConcurrentLinkedQueue<>();

        private final AtomicLong totalFlushCount = new AtomicLong();
        private final AtomicLong totalFlushedBytes = new AtomicLong();
        private volatile long lastFlushOffset;
        private volatile long lastFlushLength;
        private long accumulatedWriterSpinWaitNs;

        public SlotRingMath(long slotCapacityBytes, int framesInFlight) {
            this(slotCapacityBytes, framesInFlight, 0L, 1L);
        }

        public SlotRingMath(long slotCapacityBytes, int framesInFlight, long mappedBasePtr, long epoch) {
            if (slotCapacityBytes <= 0L) {
                throw new IllegalArgumentException("slotCapacityBytes must be > 0, got " + slotCapacityBytes);
            }
            if (framesInFlight <= 0) {
                throw new IllegalArgumentException("framesInFlight must be > 0, got " + framesInFlight);
            }
            this.slotCapacityBytes = slotCapacityBytes;
            this.framesInFlight = framesInFlight;
            this.totalCapacityBytes = Math.multiplyExact(slotCapacityBytes, (long) framesInFlight);
            this.mappedBasePtr = mappedBasePtr;
            this.epoch = epoch;
            this.inFlightWriters = new AtomicInteger[framesInFlight];
            this.bumpCursors = new AtomicLong[framesInFlight];
            this.slotCycles = new AtomicLongArray(framesInFlight);
            for (int i = 0; i < framesInFlight; i++) {
                this.inFlightWriters[i] = new AtomicInteger(0);
                this.bumpCursors[i] = new AtomicLong(0L);
            }
        }

        /**
         * Claims an aligned slice from the current active slot without blocking or calling OpenGL.
         *
         * <p>When {@code true} is returned, {@code inFlightWriters[out.slot]} is incremented and MUST
         * be released via {@link #finishWrite(Slice)} (or {@link #commitSlice(Slice, int, long, long)})
         * in a {@code try/finally} block.
         */
        public boolean tryClaimSlice(int bytes, int align, Slice out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            if (bytes < 0) {
                throw new IllegalArgumentException("bytes must be >= 0, got " + bytes);
            }
            if (align <= 0 || (align & (align - 1)) != 0) {
                throw new IllegalArgumentException("align must be a power of 2, got " + align);
            }
            out.clear();
            if (bytes == 0 || closed) {
                return false;
            }

            int slot = activeSlot;
            AtomicInteger writers = inFlightWriters[slot];
            // Increment writer guard BEFORE verifying slot match & bumping cursor (Dekker ordering).
            writers.incrementAndGet();
            try {
                if (closed || activeSlot != slot) {
                    writers.decrementAndGet();
                    return false;
                }
                long cycle = slotCycles.get(slot);
                AtomicLong cursor = bumpCursors[slot];
                while (true) {
                    long cur = cursor.get();
                    long aligned = alignUp(cur, align);
                    long next = aligned + bytes;
                    if (next > slotCapacityBytes) {
                        writers.decrementAndGet();
                        return false;
                    }
                    if (cursor.compareAndSet(cur, next)) {
                        long bufOffset = (long) slot * slotCapacityBytes + aligned;
                        out.slot = slot;
                        out.bufferOffset = bufOffset;
                        out.writePtr = mappedBasePtr != 0L ? mappedBasePtr + bufOffset : bufOffset;
                        out.byteLength = bytes;
                        out.epoch = epoch;
                        out.slotCycle = cycle;
                        out.activeWrite = true;
                        return true;
                    }
                }
            } catch (Throwable t) {
                writers.decrementAndGet();
                throw t;
            }
        }

        /**
         * Enqueues a completion descriptor and releases {@code inFlightWriters[slice.slot]} cleanly.
         */
        public void commitSlice(Slice slice, int dstTargetToken, long dstOffset, long completionToken) {
            if (slice == null) {
                throw new IllegalArgumentException("slice must not be null");
            }
            try {
                if (slice.slot >= 0 && slice.slot < framesInFlight && slice.byteLength > 0) {
                    completionQueue.offer(new CompletionRecord(
                        slice.slot,
                        slice.bufferOffset,
                        slice.byteLength,
                        dstTargetToken,
                        dstOffset,
                        completionToken,
                        slice.slotCycle,
                        slice.epoch
                    ));
                }
            } finally {
                finishWrite(slice);
            }
        }

        /**
         * Idempotently decrements {@code inFlightWriters[slice.slot]} for a claimed slice.
         */
        public void finishWrite(Slice slice) {
            if (slice == null || !slice.activeWrite) {
                return;
            }
            slice.activeWrite = false;
            int slot = slice.slot;
            if (slot >= 0 && slot < framesInFlight) {
                inFlightWriters[slot].decrementAndGet();
            }
        }

        public CompletionRecord pollCompletion() {
            return completionQueue.poll();
        }

        public int pendingCompletionCount() {
            return completionQueue.size();
        }

        public int peekNextSlot() {
            return (activeSlot + 1) % framesInFlight;
        }

        /**
         * Rotates {@code activeSlot} to {@code (activeSlot + 1) % framesInFlight}, waits on the
         * incoming slot's fence via {@code nextSlotFenceWaiter}, waits until all in-flight writers on
         * the retiring slot finish, and records the contiguous byte range requiring a single flush.
         */
        public void rotateAndWaitWriters(IntConsumer nextSlotFenceWaiter, FlushedSlot out) {
            if (out == null) {
                throw new IllegalArgumentException("out must not be null");
            }
            int oldSlot = activeSlot;
            int nextSlot = (oldSlot + 1) % framesInFlight;
            if (nextSlotFenceWaiter != null) {
                nextSlotFenceWaiter.accept(nextSlot);
            }
            slotCycles.incrementAndGet(nextSlot);
            bumpCursors[nextSlot].set(0L);
            activeSlot = nextSlot;

            if (inFlightWriters[oldSlot].get() > 0) {
                long spinStart = System.nanoTime();
                while (inFlightWriters[oldSlot].get() > 0) {
                    Thread.onSpinWait();
                }
                accumulatedWriterSpinWaitNs += System.nanoTime() - spinStart;
            }

            long writtenBytes = Math.min(slotCapacityBytes, bumpCursors[oldSlot].get());
            long flushOffset = (long) oldSlot * slotCapacityBytes;
            boolean flushed = writtenBytes > 0L;
            if (flushed) {
                totalFlushCount.incrementAndGet();
                totalFlushedBytes.addAndGet(writtenBytes);
                lastFlushOffset = flushOffset;
                lastFlushLength = writtenBytes;
            }

            out.slot = oldSlot;
            out.bufferOffset = flushOffset;
            out.byteLength = writtenBytes;
            out.flushed = flushed;
            out.slotCycle = slotCycles.get(oldSlot);
        }

        public void beginCloseAndDrainWriters() {
            closed = true;
            for (int i = 0; i < framesInFlight; i++) {
                while (inFlightWriters[i].get() > 0) {
                    Thread.onSpinWait();
                }
            }
            completionQueue.clear();
        }

        public static long alignUp(long value, int align) {
            long mask = align - 1L;
            return (value + mask) & ~mask;
        }

        public int activeSlot() {
            return activeSlot;
        }

        public int inFlightWriterCount(int slot) {
            return inFlightWriters[slot].get();
        }

        public long slotCursorBytes(int slot) {
            return bumpCursors[slot].get();
        }

        public long slotCycle(int slot) {
            return slotCycles.get(slot);
        }

        public boolean isSlotCycleValid(int slot, long cycle) {
            return !closed && slot >= 0 && slot < framesInFlight && slotCycles.get(slot) == cycle;
        }

        public long slotCapacityBytes() {
            return slotCapacityBytes;
        }

        public int framesInFlight() {
            return framesInFlight;
        }

        public long totalCapacityBytes() {
            return totalCapacityBytes;
        }

        public long epoch() {
            return epoch;
        }

        public long totalFlushCount() {
            return totalFlushCount.get();
        }

        public long totalFlushedBytes() {
            return totalFlushedBytes.get();
        }

        public long lastFlushOffset() {
            return lastFlushOffset;
        }

        public long lastFlushLength() {
            return lastFlushLength;
        }

        public long consumeWriterSpinWaitNs() {
            long ns = accumulatedWriterSpinWaitNs;
            accumulatedWriterSpinWaitNs = 0L;
            return ns;
        }
    }

    private final GlBuffer buffer;
    private final long mappedBasePtr;
    private final SlotRingMath ringMath;
    private final long[] fences;
    private final FlushedSlot reusableFlushedSlot = new FlushedSlot();
    private final IntConsumer fenceWaitCallback = this::waitAndDeleteFence;
    private long accumulatedFenceWaitNs;
    private volatile boolean closed;

    public WorkerStagingPool() {
        this(DEFAULT_SLOT_BYTES, DEFAULT_FRAMES_IN_FLIGHT);
    }

    public WorkerStagingPool(long slotCapacityBytes) {
        this(slotCapacityBytes, DEFAULT_FRAMES_IN_FLIGHT);
    }

    public WorkerStagingPool(long slotCapacityBytes, int framesInFlight) {
        validateStorageFlags(STORAGE_FLAGS);
        validateMapFlags(MAP_FLAGS);

        long totalBytes = Math.multiplyExact(slotCapacityBytes, (long) framesInFlight);
        long assignedEpoch = NEXT_EPOCH.getAndIncrement();
        this.fences = new long[framesInFlight];
        this.buffer = new GlBuffer();
        boolean mappedOk = false;
        try {
            this.buffer.allocateImmutable(totalBytes, STORAGE_FLAGS);
            ByteBuffer mapped = GL45C.glMapNamedBufferRange(
                buffer.id(),
                0L,
                totalBytes,
                MAP_FLAGS
            );
            if (mapped == null) {
                throw new IllegalStateException("glMapNamedBufferRange returned null for WorkerStagingPool");
            }
            this.mappedBasePtr = MemoryUtil.memAddress(mapped);
            this.ringMath = new SlotRingMath(slotCapacityBytes, framesInFlight, mappedBasePtr, assignedEpoch);
            mappedOk = true;
        } finally {
            if (!mappedOk) {
                this.buffer.close();
            }
        }
    }

    public static void validateStorageFlags(int flags) {
        ExplicitFlushRingBuffer.validateStorageFlags(flags);
    }

    public static void validateMapFlags(int flags) {
        ExplicitFlushRingBuffer.validateMapFlags(flags);
    }

    /**
     * Worker-thread lock-free claim API. Performs ZERO OpenGL calls and ZERO blocking.
     *
     * <p>When {@code true} is returned, callers MUST invoke {@link #finishWrite(Slice)} (or
     * {@link #commitSlice(Slice, int, long, long)}) inside a {@code try/finally} block.
     */
    public boolean tryClaimSlice(int bytes, int align, Slice out) {
        if (closed) {
            if (out != null) {
                out.clear();
            }
            return false;
        }
        return ringMath.tryClaimSlice(bytes, align, out);
    }

    public void commitSlice(Slice slice, int dstTargetToken, long dstOffset, long completionToken) {
        ringMath.commitSlice(slice, dstTargetToken, dstOffset, completionToken);
    }

    public void finishWrite(Slice slice) {
        ringMath.finishWrite(slice);
    }

    public CompletionRecord pollCompletion() {
        return ringMath.pollCompletion();
    }

    public int pendingCompletionCount() {
        return ringMath.pendingCompletionCount();
    }

    public int peekNextSlot() {
        return ringMath.peekNextSlot();
    }

    /**
     * Render-thread Pass 1 API: rotates {@code activeSlot}, waits on {@code fences[nextSlot]} if
     * non-zero, spins until {@code inFlightWriters[oldSlot] == 0}, and issues at most ONE
     * {@code glFlushMappedNamedBufferRange} over {@code [oldSlot * slotBytes, flushedBytes)}.
     *
     * <p>Returns a reusable pool-owned {@link FlushedSlot} (zero heap allocation).
     */
    public FlushedSlot rotateAndFlushActiveSlot() {
        rotateAndFlushActiveSlot(reusableFlushedSlot);
        return reusableFlushedSlot;
    }

    public void rotateAndFlushActiveSlot(FlushedSlot out) {
        ensureOpen();
        ringMath.rotateAndWaitWriters(fenceWaitCallback, out);
        if (out.flushed) {
            long totalCap = totalCapacityBytes();
            if (out.bufferOffset < 0L || out.byteLength <= 0L || out.byteLength > totalCap - out.bufferOffset) {
                throw new IndexOutOfBoundsException(
                    "WorkerStagingPool flush range [" + out.bufferOffset + ", " + (out.bufferOffset + out.byteLength)
                        + ") exceeds capacity " + totalCap
                );
            }
            GL45C.glFlushMappedNamedBufferRange(buffer.id(), out.bufferOffset, out.byteLength);
        }
    }

    /**
     * Inserts a {@code glFenceSync} after Pass 1 DMA copies from {@code slot} have been issued.
     */
    public void markSlotSubmitted(int slot) {
        ensureOpen();
        if (slot < 0 || slot >= fences.length) {
            throw new IllegalArgumentException("Invalid slot " + slot);
        }
        if (fences[slot] != 0L) {
            GL32C.glDeleteSync(fences[slot]);
        }
        fences[slot] = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    public boolean isSlotCycleValid(int slot, long slotCycle) {
        return !closed && ringMath.isSlotCycleValid(slot, slotCycle);
    }

    public int bufferId() {
        return buffer.id();
    }

    public GlBuffer buffer() {
        return buffer;
    }

    public long mappedBasePtr() {
        return mappedBasePtr;
    }

    public long slotCapacityBytes() {
        return ringMath.slotCapacityBytes();
    }

    public int framesInFlight() {
        return ringMath.framesInFlight();
    }

    public long totalCapacityBytes() {
        return ringMath.totalCapacityBytes();
    }

    public long epoch() {
        return ringMath.epoch();
    }

    public int activeSlot() {
        return ringMath.activeSlot();
    }

    public long totalFlushCount() {
        return ringMath.totalFlushCount();
    }

    public long totalFlushedBytes() {
        return ringMath.totalFlushedBytes();
    }

    public long lastFlushOffset() {
        return ringMath.lastFlushOffset();
    }

    public long lastFlushLength() {
        return ringMath.lastFlushLength();
    }

    public boolean isClosed() {
        return closed;
    }

    public long consumeFenceWaitNs() {
        long ns = accumulatedFenceWaitNs + ringMath.consumeWriterSpinWaitNs();
        accumulatedFenceWaitNs = 0L;
        return ns;
    }

    public void waitForAllFences() {
        for (int i = 0; i < fences.length; i++) {
            waitAndDeleteFence(i);
        }
    }

    private void waitAndDeleteFence(int slot) {
        long fence = fences[slot];
        if (fence == 0L) {
            return;
        }
        long t0 = System.nanoTime();
        try {
            long elapsed = 0L;
            int flags = GL32C.GL_SYNC_FLUSH_COMMANDS_BIT;
            long timeout = 0L;
            while (true) {
                int status = GL32C.glClientWaitSync(fence, flags, timeout);
                if (status == GL32C.GL_ALREADY_SIGNALED || status == GL32C.GL_CONDITION_SATISFIED) {
                    break;
                }
                if (status == GL32C.GL_WAIT_FAILED) {
                    GL32C.glDeleteSync(fence);
                    fences[slot] = 0L;
                    throw new IllegalStateException("glClientWaitSync failed for worker staging slot " + slot);
                }
                if (elapsed >= MAX_FENCE_WAIT_NS) {
                    GL32C.glDeleteSync(fence);
                    fences[slot] = 0L;
                    throw new IllegalStateException("Timed out waiting for worker staging slot " + slot + " GPU fence");
                }
                flags = 0;
                timeout = FENCE_POLL_STEP_NS;
                elapsed += FENCE_POLL_STEP_NS;
            }
            GL32C.glDeleteSync(fence);
            fences[slot] = 0L;
        } finally {
            accumulatedFenceWaitNs += System.nanoTime() - t0;
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("WorkerStagingPool is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try {
                ringMath.beginCloseAndDrainWriters();
                waitForAllFences();
            } finally {
                for (int i = 0; i < fences.length; i++) {
                    if (fences[i] != 0L) {
                        GL32C.glDeleteSync(fences[i]);
                        fences[i] = 0L;
                    }
                }
                Arrays.fill(fences, 0L);
                if (!buffer.isClosed()) {
                    GL45C.glUnmapNamedBuffer(buffer.id());
                    buffer.close();
                }
            }
        }
    }
}
