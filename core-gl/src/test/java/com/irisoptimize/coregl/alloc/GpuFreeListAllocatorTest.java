package com.irisoptimize.coregl.alloc;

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
}
