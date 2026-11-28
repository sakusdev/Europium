package com.irisoptimize.coregl.alloc;

import java.util.BitSet;

/**
 * O(1) fixed-slot free-stack allocator for GPU pages/clusters (e.g., SparseLightPool 4KB pages,
 * SectionTable entries) with zero per-call object allocation and double-free detection.
 */
public final class GpuFreeListAllocator {
    public static final int INVALID_INDEX = -1;

    private final int capacity;
    private final int[] freeStack;
    private final BitSet allocatedMask;
    private int freeTop;

    public GpuFreeListAllocator(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be > 0, got " + capacity);
        }
        this.capacity = capacity;
        this.freeStack = new int[capacity];
        this.allocatedMask = new BitSet(capacity);
        // Push in reverse order so sequential initial allocations yield 0, 1, 2, ...
        for (int i = 0; i < capacity; i++) {
            this.freeStack[i] = (capacity - 1) - i;
        }
        this.freeTop = capacity;
    }

    /**
     * Allocates one slot in O(1) time.
     *
     * @return slot index in {@code [0, capacity)}, or {@link #INVALID_INDEX} if exhausted.
     */
    public int allocate() {
        if (freeTop == 0) {
            return INVALID_INDEX;
        }
        int index = freeStack[--freeTop];
        allocatedMask.set(index);
        return index;
    }

    /**
     * Returns a previously allocated slot to the free stack in O(1) time.
     */
    public void free(int index) {
        if (index < 0 || index >= capacity) {
            throw new IndexOutOfBoundsException("Slot index out of bounds: " + index + " (capacity=" + capacity + ")");
        }
        if (!allocatedMask.get(index)) {
            throw new IllegalStateException("Double free or freeing unallocated slot index: " + index);
        }
        allocatedMask.clear(index);
        freeStack[freeTop++] = index;
    }

    public boolean isAllocated(int index) {
        if (index < 0 || index >= capacity) {
            return false;
        }
        return allocatedMask.get(index);
    }

    public int capacity() {
        return capacity;
    }

    public int freeCount() {
        return freeTop;
    }

    public int allocatedCount() {
        return capacity - freeTop;
    }

    public boolean isExhausted() {
        return freeTop == 0;
    }

    public boolean isEmpty() {
        return freeTop == capacity;
    }
}
