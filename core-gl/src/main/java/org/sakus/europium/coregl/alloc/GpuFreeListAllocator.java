package org.sakus.europium.coregl.alloc;

import java.util.BitSet;

/**
 * O(1) free-stack allocator for GPU pages/clusters/sections (e.g., SparseLightPool 4KB pages,
 * SectionTable entries, ClusterMeta slots) with zero per-call object allocation, double-free
 * detection, and dynamic capacity growth.
 */
public final class GpuFreeListAllocator {
    public static final int INVALID_INDEX = -1;

    private int capacity;
    private int[] freeStack;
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

    /**
     * Grows slot capacity to {@code newCapacity}, pushing new slots {@code [oldCapacity, newCapacity)}
     * beneath existing free slots so previously freed slots remain at the top of the stack.
     */
    public void growCapacity(int newCapacity) {
        if (newCapacity <= capacity) {
            throw new IllegalArgumentException(
                "newCapacity (" + newCapacity + ") must be > current capacity (" + capacity + ")"
            );
        }
        int delta = newCapacity - capacity;
        int[] nextStack = new int[newCapacity];
        if (freeTop > 0) {
            System.arraycopy(freeStack, 0, nextStack, delta, freeTop);
        }
        for (int i = 0; i < delta; i++) {
            nextStack[i] = (newCapacity - 1) - i;
        }
        this.freeStack = nextStack;
        this.freeTop += delta;
        this.capacity = newCapacity;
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
