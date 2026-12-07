package org.sakus.europium.coregl.alloc;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GpuFreeListAllocatorTest {

    @Test
    void allocatesInOrderHandlesExhaustionAndFreesWithoutLeaks() {
        int cap = 16;
        GpuFreeListAllocator allocator = new GpuFreeListAllocator(cap);
        assertTrue(allocator.isEmpty());
        assertEquals(cap, allocator.freeCount());
        assertEquals(0, allocator.allocatedCount());

        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < cap; i++) {
            int slot = allocator.allocate();
            assertEquals(i, slot);
            assertTrue(allocator.isAllocated(slot));
            assertTrue(seen.add(slot));
        }

        assertTrue(allocator.isExhausted());
        assertEquals(0, allocator.freeCount());
        assertEquals(cap, allocator.allocatedCount());
        assertEquals(GpuFreeListAllocator.INVALID_INDEX, allocator.allocate());

        // Free a few slots and re-allocate (LIFO reuse)
        allocator.free(5);
        allocator.free(12);
        assertFalse(allocator.isAllocated(5));
        assertFalse(allocator.isAllocated(12));
        assertEquals(2, allocator.freeCount());

        assertEquals(12, allocator.allocate());
        assertEquals(5, allocator.allocate());
        assertEquals(GpuFreeListAllocator.INVALID_INDEX, allocator.allocate());

        // Free all slots and verify zero leaks
        for (int i = 0; i < cap; i++) {
            allocator.free(i);
        }
        assertTrue(allocator.isEmpty());
        assertEquals(cap, allocator.freeCount());
        assertEquals(0, allocator.allocatedCount());
    }

    @Test
    void rejectsDoubleFreeAndOutOfBounds() {
        GpuFreeListAllocator allocator = new GpuFreeListAllocator(4);
        int slot = allocator.allocate();
        allocator.free(slot);

        assertThrows(IllegalStateException.class, () -> allocator.free(slot));
        assertThrows(IndexOutOfBoundsException.class, () -> allocator.free(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> allocator.free(4));
        assertThrows(IllegalArgumentException.class, () -> new GpuFreeListAllocator(0));
    }

    @Test
    void sparseLightPoolDefaultCapacityCycleHasZeroLeaks() {
        int maxLightPages = 24_576;
        GpuFreeListAllocator pool = new GpuFreeListAllocator(maxLightPages);
        int[] pages = new int[maxLightPages];
        for (int i = 0; i < maxLightPages; i++) {
            pages[i] = pool.allocate();
            assertNotEquals(GpuFreeListAllocator.INVALID_INDEX, pages[i]);
        }
        assertTrue(pool.isExhausted());
        assertEquals(GpuFreeListAllocator.INVALID_INDEX, pool.allocate());
        for (int p : pages) {
            pool.free(p);
        }
        assertTrue(pool.isEmpty());
    }

    @Test
    void growCapacityPreservesExistingFreeSlotsAndMaintainsExactCounts() {
        GpuFreeListAllocator allocator = new GpuFreeListAllocator(4);
        int s0 = allocator.allocate();
        int s1 = allocator.allocate();
        int s2 = allocator.allocate();
        int s3 = allocator.allocate();
        assertEquals(0, s0);
        assertEquals(1, s1);
        assertEquals(2, s2);
        assertEquals(3, s3);
        assertTrue(allocator.isExhausted());

        // Free one existing slot before growing
        allocator.free(1);
        assertEquals(3, allocator.allocatedCount());
        assertEquals(1, allocator.freeCount());

        allocator.growCapacity(8);
        assertEquals(8, allocator.capacity());
        assertEquals(3, allocator.allocatedCount());
        assertEquals(5, allocator.freeCount());
        assertTrue(allocator.isAllocated(0));
        assertFalse(allocator.isAllocated(1));
        assertTrue(allocator.isAllocated(2));
        assertTrue(allocator.isAllocated(3));

        // Previously freed slot remains at top of stack, followed by new slots 4..7
        assertEquals(1, allocator.allocate());
        assertEquals(4, allocator.allocate());
        assertEquals(5, allocator.allocate());
        assertEquals(6, allocator.allocate());
        assertEquals(7, allocator.allocate());
        assertEquals(8, allocator.allocatedCount());
        assertEquals(0, allocator.freeCount());
        assertEquals(GpuFreeListAllocator.INVALID_INDEX, allocator.allocate());
    }
}
