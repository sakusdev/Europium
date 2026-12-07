package org.sakus.europium.coregl.alloc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RangeFreeListAllocatorTest {

    @Test
    void firstFitAllocatesCoalescesNeighborsAndRejectsInvalidOperations() {
        RangeFreeListAllocator alloc = new RangeFreeListAllocator(100);
        assertEquals(100, alloc.capacity());
        assertEquals(0, alloc.allocatedUnits());
        assertEquals(100, alloc.freeUnits());
        assertEquals(1, alloc.freeSegmentCount());
        assertEquals(100, alloc.maxContiguousFree());

        int a = alloc.allocate(20);
        int b = alloc.allocate(30);
        int c = alloc.allocate(50);
        assertEquals(0, a);
        assertEquals(20, b);
        assertEquals(50, c);
        assertEquals(100, alloc.allocatedUnits());
        assertEquals(0, alloc.freeUnits());
        assertEquals(0, alloc.freeSegmentCount());
        assertEquals(0, alloc.maxContiguousFree());
        assertEquals(RangeFreeListAllocator.INVALID_OFFSET, alloc.allocate(1));

        // Free a and c separately -> 2 non-contiguous free segments [0,20) and [50,100)
        alloc.free(a, 20);
        alloc.free(c, 50);
        assertEquals(30, alloc.allocatedUnits());
        assertEquals(70, alloc.freeUnits());
        assertEquals(2, alloc.freeSegmentCount());
        assertEquals(50, alloc.maxContiguousFree());

        // Double free / overlap must throw
        assertThrows(IllegalStateException.class, () -> alloc.free(0, 10));
        assertThrows(IllegalStateException.class, () -> alloc.free(15, 10));
        assertThrows(IllegalStateException.class, () -> alloc.free(40, 15));
        assertThrows(IndexOutOfBoundsException.class, () -> alloc.free(-1, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> alloc.free(95, 10));
        assertThrows(IllegalArgumentException.class, () -> alloc.allocate(0));
        assertThrows(IllegalArgumentException.class, () -> alloc.free(0, 0));

        // Free middle block b -> coalesces predecessor a and successor c into single [0,100) segment
        alloc.free(b, 30);
        assertEquals(0, alloc.allocatedUnits());
        assertEquals(100, alloc.freeUnits());
        assertEquals(1, alloc.freeSegmentCount());
        assertEquals(100, alloc.maxContiguousFree());
    }

    @Test
    void growCapacityCoalescesTrailingFreeSegmentAndHandlesFragmentedTail() {
        RangeFreeListAllocator alloc = new RangeFreeListAllocator(32);
        int p0 = alloc.allocate(16);
        int p1 = alloc.allocate(16);
        assertEquals(0, p0);
        assertEquals(16, p1);

        // No trailing free segment -> grow appends new segment [32, 64)
        alloc.growCapacity(64);
        assertEquals(64, alloc.capacity());
        assertEquals(32, alloc.allocatedUnits());
        assertEquals(32, alloc.freeUnits());
        assertEquals(1, alloc.freeSegmentCount());
        assertEquals(32, alloc.maxContiguousFree());

        // Trailing free segment exists -> grow coalesces [32, 64) + [64, 128) = [32, 128)
        alloc.growCapacity(128);
        assertEquals(128, alloc.capacity());
        assertEquals(1, alloc.freeSegmentCount());
        assertEquals(96, alloc.maxContiguousFree());

        int p2 = alloc.allocate(80);
        assertEquals(32, p2);
        assertEquals(16, alloc.freeUnits());

        // Fragmented middle free + partial tail
        alloc.free(p0, 16);
        assertEquals(2, alloc.freeSegmentCount());
        assertEquals(16, alloc.maxContiguousFree());
        assertEquals(RangeFreeListAllocator.INVALID_OFFSET, alloc.allocate(24));

        // Grow enough to satisfy 24 contiguous units at tail [112, 144)
        alloc.growCapacity(144);
        assertEquals(2, alloc.freeSegmentCount());
        assertEquals(32, alloc.maxContiguousFree());
        int p3 = alloc.allocate(24);
        assertEquals(112, p3);
    }

    @Test
    void diagnosticMetricsAndStrictNonOverlappingRelocationCompactHolesToSingleFreeSegment() {
        RangeFreeListAllocator alloc = new RangeFreeListAllocator(100);
        assertEquals(0, alloc.firstFreeSegmentStart());
        assertEquals(100, alloc.firstFreeSegmentLength());
        assertFalse(alloc.hasHoles());
        assertEquals(0.0f, alloc.fragmentationRatio(), 1e-6f);

        int a = alloc.allocate(20); // [0, 20)
        int b = alloc.allocate(15); // [20, 35)
        int c = alloc.allocate(25); // [35, 60)
        int d = alloc.allocate(10); // [60, 70)
        int e = alloc.allocate(30); // [70, 100)
        assertEquals(-1, alloc.firstFreeSegmentStart());
        assertEquals(0, alloc.firstFreeSegmentLength());
        assertFalse(alloc.hasHoles());
        assertEquals(0.0f, alloc.fragmentationRatio(), 1e-6f);

        // Free a ([0,20)) and c ([35,60)) -> free segments [0,20), [35,60)
        alloc.free(a, 20);
        alloc.free(c, 25);
        assertTrue(alloc.hasHoles());
        assertEquals(0, alloc.firstFreeSegmentStart());
        assertEquals(20, alloc.firstFreeSegmentLength());
        assertTrue(alloc.fragmentationRatio() > 0.4f);

        // b at [20, 35) length 15 can relocate into [0, 20) -> newOffset=0, 0+15 <= 20
        int newB = alloc.tryRelocateNonOverlapping(b, 15);
        assertEquals(0, newB);
        assertTrue(newB + 15 <= b);
        // [0, 15) allocated, [15, 60) coalesced free, [60, 70) allocated (d), [70, 100) allocated (e)
        assertEquals(15, alloc.firstFreeSegmentStart());
        assertEquals(45, alloc.firstFreeSegmentLength());
        assertEquals(1, alloc.freeSegmentCount());
        assertTrue(alloc.hasHoles());

        // e ([70, 100), len 30) fits in [15, 60) -> newOffset=15, 15+30=45 <= 70
        int newE = alloc.tryRelocateNonOverlapping(e, 30);
        assertEquals(15, newE);
        assertTrue(newE + 30 <= e);

        // d ([60, 70), len 10) fits in [45, 60) -> newOffset=45, 45+10=55 <= 60
        int newD = alloc.tryRelocateNonOverlapping(d, 10);
        assertEquals(45, newD);
        assertTrue(newD + 10 <= d);

        // All allocated blocks are now packed at [0, 55), single trailing free segment [55, 100)
        assertEquals(1, alloc.freeSegmentCount());
        assertEquals(55, alloc.firstFreeSegmentStart());
        assertEquals(45, alloc.firstFreeSegmentLength());
        assertFalse(alloc.hasHoles());
        assertEquals(0.0f, alloc.fragmentationRatio(), 1e-6f);
        assertEquals(55, alloc.allocatedUnits());

        // No lower free segment exists for [0, 15) or [15, 45) or [45, 55)
        assertEquals(RangeFreeListAllocator.INVALID_OFFSET, alloc.tryRelocateNonOverlapping(newB, 15));
        assertEquals(RangeFreeListAllocator.INVALID_OFFSET, alloc.tryRelocateNonOverlapping(newE, 30));
        assertEquals(RangeFreeListAllocator.INVALID_OFFSET, alloc.tryRelocateNonOverlapping(newD, 10));

        // Invalid range checks do not mutate allocator state
        assertThrows(IllegalStateException.class, () -> alloc.tryRelocateNonOverlapping(55, 10));
        assertThrows(IllegalArgumentException.class, () -> alloc.tryRelocateNonOverlapping(0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> alloc.tryRelocateNonOverlapping(95, 10));
        assertEquals(55, alloc.allocatedUnits());
        assertEquals(1, alloc.freeSegmentCount());
    }
}
