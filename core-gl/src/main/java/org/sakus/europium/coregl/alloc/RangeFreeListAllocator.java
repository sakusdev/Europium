package org.sakus.europium.coregl.alloc;

import java.util.Arrays;

/**
 * Coalescing variable-size interval allocator over {@code [0, capacity)}.
 *
 * <p>Backed by sorted primitive {@code int[]} arrays ({@code starts}, {@code lengths}) so
 * allocation and deallocation perform zero per-call object allocations.
 */
public final class RangeFreeListAllocator {
    public static final int INVALID_OFFSET = -1;
    private static final int INITIAL_SEGMENT_ARRAY_CAP = 16;

    private int[] starts;
    private int[] lengths;
    private int segmentCount;
    private int capacity;
    private int allocatedUnits;

    public RangeFreeListAllocator(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be > 0, got " + capacity);
        }
        this.starts = new int[INITIAL_SEGMENT_ARRAY_CAP];
        this.lengths = new int[INITIAL_SEGMENT_ARRAY_CAP];
        this.starts[0] = 0;
        this.lengths[0] = capacity;
        this.segmentCount = 1;
        this.capacity = capacity;
        this.allocatedUnits = 0;
    }

    /**
     * First-fit variable-size allocation over {@code [0, capacity)}.
     *
     * @return starting unit offset, or {@link #INVALID_OFFSET} if no contiguous segment fits.
     */
    public int allocate(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("length must be > 0, got " + length);
        }
        for (int i = 0; i < segmentCount; i++) {
            int segLen = lengths[i];
            if (segLen >= length) {
                int offset = starts[i];
                if (segLen == length) {
                    int remaining = segmentCount - i - 1;
                    if (remaining > 0) {
                        System.arraycopy(starts, i + 1, starts, i, remaining);
                        System.arraycopy(lengths, i + 1, lengths, i, remaining);
                    }
                    segmentCount--;
                } else {
                    starts[i] = offset + length;
                    lengths[i] = segLen - length;
                }
                allocatedUnits += length;
                return offset;
            }
        }
        return INVALID_OFFSET;
    }

    /**
     * Frees a previously allocated contiguous interval {@code [offset, offset + length)},
     * validating bounds and non-overlap and coalescing adjacent free segments.
     */
    public void free(int offset, int length) {
        int idx = validateFreeRange(offset, length);
        int freeEnd = offset + length;

        boolean mergePrev = idx > 0 && (starts[idx - 1] + lengths[idx - 1] == offset);
        boolean mergeNext = idx < segmentCount && (freeEnd == starts[idx]);

        if (mergePrev && mergeNext) {
            lengths[idx - 1] += length + lengths[idx];
            int remaining = segmentCount - idx - 1;
            if (remaining > 0) {
                System.arraycopy(starts, idx + 1, starts, idx, remaining);
                System.arraycopy(lengths, idx + 1, lengths, idx, remaining);
            }
            segmentCount--;
        } else if (mergePrev) {
            lengths[idx - 1] += length;
        } else if (mergeNext) {
            starts[idx] = offset;
            lengths[idx] += length;
        } else {
            ensureSegmentCapacity(segmentCount + 1);
            int remaining = segmentCount - idx;
            if (remaining > 0) {
                System.arraycopy(starts, idx, starts, idx + 1, remaining);
                System.arraycopy(lengths, idx, lengths, idx + 1, remaining);
            }
            starts[idx] = offset;
            lengths[idx] = length;
            segmentCount++;
        }

        allocatedUnits -= length;
    }

    /**
     * Searches free segments from index {@code 0} upward for the lowest {@code starts[i]} where
     * {@code lengths[i] >= length} AND {@code starts[i] + length <= oldOffset} (strict non-overlap
     * for {@code glCopyNamedBufferSubData}). If found, allocates {@code newOffset}, frees
     * {@code [oldOffset, oldOffset + length)}, and returns {@code newOffset}; otherwise returns
     * {@link #INVALID_OFFSET} without mutating state.
     */
    public int tryRelocateNonOverlapping(int oldOffset, int length) {
        validateFreeRange(oldOffset, length);
        for (int i = 0; i < segmentCount; i++) {
            int candidateStart = starts[i];
            if ((long) candidateStart + length > oldOffset) {
                break;
            }
            int segLen = lengths[i];
            if (segLen >= length) {
                if (segLen == length) {
                    int remaining = segmentCount - i - 1;
                    if (remaining > 0) {
                        System.arraycopy(starts, i + 1, starts, i, remaining);
                        System.arraycopy(lengths, i + 1, lengths, i, remaining);
                    }
                    segmentCount--;
                } else {
                    starts[i] = candidateStart + length;
                    lengths[i] = segLen - length;
                }
                allocatedUnits += length;
                free(oldOffset, length);
                return candidateStart;
            }
        }
        return INVALID_OFFSET;
    }

    private int validateFreeRange(int offset, int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("length must be > 0, got " + length);
        }
        if (offset < 0 || (long) offset + length > capacity) {
            throw new IndexOutOfBoundsException(
                "Interval [" + offset + ", " + ((long) offset + length) + ") out of bounds [0, " + capacity + ")"
            );
        }
        int freeEnd = offset + length;
        int idx = lowerBound(offset);

        if (idx > 0) {
            int prevEnd = starts[idx - 1] + lengths[idx - 1];
            if (prevEnd > offset) {
                throw new IllegalStateException(
                    "Double free or overlap with predecessor [" + starts[idx - 1] + ", " + prevEnd
                        + ") for [" + offset + ", " + freeEnd + ")"
                );
            }
        }
        if (idx < segmentCount) {
            if (freeEnd > starts[idx]) {
                throw new IllegalStateException(
                    "Double free or overlap with successor [" + starts[idx] + ", " + (starts[idx] + lengths[idx])
                        + ") for [" + offset + ", " + freeEnd + ")"
                );
            }
        }
        return idx;
    }

    /**
     * Grows allocator capacity to {@code newCapacity}, appending {@code [oldCapacity, newCapacity)}
     * and coalescing with any trailing free segment.
     */
    public void growCapacity(int newCapacity) {
        if (newCapacity <= capacity) {
            throw new IllegalArgumentException(
                "newCapacity (" + newCapacity + ") must be > current capacity (" + capacity + ")"
            );
        }
        int addedOffset = capacity;
        int addedLength = newCapacity - capacity;
        capacity = newCapacity;

        if (segmentCount > 0 && starts[segmentCount - 1] + lengths[segmentCount - 1] == addedOffset) {
            lengths[segmentCount - 1] += addedLength;
        } else {
            ensureSegmentCapacity(segmentCount + 1);
            starts[segmentCount] = addedOffset;
            lengths[segmentCount] = addedLength;
            segmentCount++;
        }
    }

    public int capacity() {
        return capacity;
    }

    public int allocatedUnits() {
        return allocatedUnits;
    }

    public int freeUnits() {
        return capacity - allocatedUnits;
    }

    public int freeSegmentCount() {
        return segmentCount;
    }

    public int firstFreeSegmentStart() {
        return segmentCount == 0 ? INVALID_OFFSET : starts[0];
    }

    public int firstFreeSegmentLength() {
        return segmentCount == 0 ? 0 : lengths[0];
    }

    public boolean hasHoles() {
        return segmentCount > 1 || (segmentCount == 1 && starts[0] + lengths[0] < capacity);
    }

    public float fragmentationRatio() {
        int free = freeUnits();
        if (free <= 0) {
            return 0.0f;
        }
        return 1.0f - ((float) maxContiguousFree() / (float) free);
    }

    public int maxContiguousFree() {
        int max = 0;
        for (int i = 0; i < segmentCount; i++) {
            if (lengths[i] > max) {
                max = lengths[i];
            }
        }
        return max;
    }

    private int lowerBound(int offset) {
        int lo = 0;
        int hi = segmentCount;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (starts[mid] < offset) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private void ensureSegmentCapacity(int required) {
        if (required <= starts.length) {
            return;
        }
        int nextCap = Math.max(starts.length * 2, required);
        starts = Arrays.copyOf(starts, nextCap);
        lengths = Arrays.copyOf(lengths, nextCap);
    }
}
