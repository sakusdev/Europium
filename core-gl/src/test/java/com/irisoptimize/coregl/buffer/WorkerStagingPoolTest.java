package com.irisoptimize.coregl.buffer;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL44C;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class WorkerStagingPoolTest {

    @Test
    void forbidsCoherentBitAndRequiresExplicitFlushBits() {
        assertEquals(0, WorkerStagingPool.STORAGE_FLAGS & GL44C.GL_MAP_COHERENT_BIT);
        assertEquals(0, WorkerStagingPool.MAP_FLAGS & GL44C.GL_MAP_COHERENT_BIT);
        assertNotEquals(0, WorkerStagingPool.MAP_FLAGS & GL30C.GL_MAP_FLUSH_EXPLICIT_BIT);

        assertThrows(
            IllegalArgumentException.class,
            () -> WorkerStagingPool.validateStorageFlags(WorkerStagingPool.STORAGE_FLAGS | GL44C.GL_MAP_COHERENT_BIT)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> WorkerStagingPool.validateMapFlags(WorkerStagingPool.MAP_FLAGS | GL44C.GL_MAP_COHERENT_BIT)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> WorkerStagingPool.validateMapFlags(GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT)
        );
    }

    @Test
    void slotRingMathSingleFlushInvariantAndOverflowHandling() {
        WorkerStagingPool.SlotRingMath ring = new WorkerStagingPool.SlotRingMath(256L, 3);
        WorkerStagingPool.Slice slice = new WorkerStagingPool.Slice();
        WorkerStagingPool.FlushedSlot flushed = new WorkerStagingPool.FlushedSlot();

        // Empty rotation emits 0 flushes
        ring.rotateAndWaitWriters(null, flushed);
        assertEquals(0, flushed.slot);
        assertEquals(0L, flushed.byteLength);
        assertFalse(flushed.flushed);
        assertEquals(0L, ring.totalFlushCount());
        assertEquals(1, ring.activeSlot());

        // Claim 2 aligned slices in slot 1 -> single flush covers [256, 256 + 160)
        assertTrue(ring.tryClaimSlice(100, 16, slice));
        assertEquals(1, slice.slot);
        assertEquals(256L, slice.bufferOffset);
        assertEquals(1, ring.inFlightWriterCount(1));
        ring.commitSlice(slice, 7, 1024L, 11L);
        assertEquals(0, ring.inFlightWriterCount(1));
        // Double finishWrite is a safe no-op
        ring.finishWrite(slice);
        assertEquals(0, ring.inFlightWriterCount(1));

        assertTrue(ring.tryClaimSlice(48, 16, slice));
        assertEquals(256L + 112L, slice.bufferOffset);
        ring.commitSlice(slice, 7, 2048L, 12L);

        // Exceeding slot capacity returns false without leaking inFlightWriters
        assertFalse(ring.tryClaimSlice(128, 16, slice));
        assertEquals(0, ring.inFlightWriterCount(1));

        ring.rotateAndWaitWriters(null, flushed);
        assertEquals(1, flushed.slot);
        assertEquals(256L, flushed.bufferOffset);
        assertEquals(160L, flushed.byteLength);
        assertTrue(flushed.flushed);
        assertEquals(1L, ring.totalFlushCount());
        assertEquals(2, ring.activeSlot());
        assertEquals(2, ring.pendingCompletionCount());
    }

    @Test
    void concurrentMultiWorkerClaimsAndRotationsNeverOverlapRanges() throws Exception {
        final long slotBytes = 64L * 1024L;
        final int framesInFlight = 3;
        final int workerCount = 6;
        final int writesPerWorker = 250;

        WorkerStagingPool.SlotRingMath ring = new WorkerStagingPool.SlotRingMath(slotBytes, framesInFlight, 0x1000_0000L, 42L);
        AtomicBoolean workersDone = new AtomicBoolean(false);
        CountDownLatch startLatch = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int w = 0; w < workerCount; w++) {
                final int workerId = w;
                futures.add(pool.submit(() -> {
                    WorkerStagingPool.Slice slice = new WorkerStagingPool.Slice();
                    int claimed = 0;
                    startLatch.await();
                    for (int i = 0; i < writesPerWorker; i++) {
                        int size = 12 + ((workerId * 31 + i * 17) & 255);
                        int align = ((i & 1) == 0) ? 16 : 4;
                        while (!ring.tryClaimSlice(size, align, slice)) {
                            Thread.onSpinWait();
                        }
                        try {
                            assertTrue(slice.slot >= 0 && slice.slot < framesInFlight);
                            assertEquals(42L, slice.epoch);
                            assertEquals(0x1000_0000L + slice.bufferOffset, slice.writePtr);
                            long slotBase = (long) slice.slot * slotBytes;
                            assertTrue(slice.bufferOffset >= slotBase);
                            assertTrue(slice.bufferOffset + slice.byteLength <= slotBase + slotBytes);
                            assertEquals(0L, slice.bufferOffset & (align - 1L));
                            ring.commitSlice(slice, workerId, i, ((long) workerId << 32) | i);
                            claimed++;
                        } finally {
                            ring.finishWrite(slice);
                        }
                    }
                    return claimed;
                }));
            }

            startLatch.countDown();

            WorkerStagingPool.FlushedSlot flushed = new WorkerStagingPool.FlushedSlot();
            long rotations = 0;
            while (!workersDone.get()) {
                boolean allFinished = true;
                for (Future<Integer> f : futures) {
                    if (!f.isDone()) {
                        allFinished = false;
                        break;
                    }
                }
                ring.rotateAndWaitWriters(null, flushed);
                assertEquals(0, ring.inFlightWriterCount(flushed.slot));
                rotations++;
                if (allFinished) {
                    workersDone.set(true);
                } else {
                    Thread.yield();
                }
            }
            // Final flush for any trailing writes before workersDone flipped
            ring.rotateAndWaitWriters(null, flushed);
            rotations++;

            int totalClaimed = 0;
            for (Future<Integer> f : futures) {
                totalClaimed += f.get();
            }
            assertEquals(workerCount * writesPerWorker, totalClaimed);
            assertTrue(ring.totalFlushCount() <= rotations);
            assertEquals(totalClaimed, ring.pendingCompletionCount());

            // Group completions by (slot, slotCycle) and verify zero overlapping ranges
            Map<String, List<WorkerStagingPool.CompletionRecord>> bySlotCycle = new HashMap<>();
            WorkerStagingPool.CompletionRecord rec;
            while ((rec = ring.pollCompletion()) != null) {
                String key = rec.slot + ":" + rec.slotCycle;
                bySlotCycle.computeIfAbsent(key, k -> new ArrayList<>()).add(rec);
            }
            for (List<WorkerStagingPool.CompletionRecord> records : bySlotCycle.values()) {
                records.sort(Comparator.comparingLong(r -> r.srcBufferOffset));
                long prevEnd = -1L;
                for (WorkerStagingPool.CompletionRecord r : records) {
                    long slotBase = (long) r.slot * slotBytes;
                    assertTrue(r.srcBufferOffset >= slotBase);
                    assertTrue(r.srcBufferOffset + r.byteLength <= slotBase + slotBytes);
                    assertTrue(r.srcBufferOffset >= prevEnd,
                        "Overlapping worker staging range: prevEnd=" + prevEnd + " curStart=" + r.srcBufferOffset);
                    prevEnd = r.srcBufferOffset + r.byteLength;
                }
            }

            ring.beginCloseAndDrainWriters();
            for (int s = 0; s < framesInFlight; s++) {
                assertEquals(0, ring.inFlightWriterCount(s));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
