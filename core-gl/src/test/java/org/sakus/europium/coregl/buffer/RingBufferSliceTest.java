package org.sakus.europium.coregl.buffer;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL44C;

import static org.junit.jupiter.api.Assertions.*;

class RingBufferSliceTest {

    @Test
    void tripleBufferedSliceMathAndSingleFlushPerFrame() {
        ExplicitFlushRingBuffer.RingSliceMath math = new ExplicitFlushRingBuffer.RingSliceMath(1024L, 3);
        assertEquals(3072L, math.totalCapacityBytes());

        // Frame 0 (slot 0)
        assertEquals(0, math.beginFrame());
        long off0 = math.allocateBufferOffset(20, 16);
        assertEquals(0L, off0);
        long off1 = math.allocateBufferOffset(48, 16);
        assertEquals(32L, off1);
        assertEquals(80L, math.writtenBytesInCurrentFrame());

        assertTrue(math.prepareSingleFlush());
        assertEquals(0L, math.lastFlushOffset());
        assertEquals(80L, math.lastFlushLength());
        assertFalse(math.prepareSingleFlush()); // never flush twice in the same frame
        assertEquals(1, math.flushCountThisFrame());
        assertEquals(0, math.endFrame());

        // Frame 1 (slot 1, empty -> 0 flushes)
        assertEquals(1, math.beginFrame());
        assertFalse(math.prepareSingleFlush());
        assertEquals(0, math.flushCountThisFrame());
        assertEquals(1, math.endFrame());

        // Frame 2 (slot 2)
        assertEquals(2, math.beginFrame());
        long off2 = math.allocateBufferOffset(64, 64);
        assertEquals(2048L, off2);
        assertTrue(math.prepareSingleFlush());
        assertEquals(2048L, math.lastFlushOffset());
        assertEquals(64L, math.lastFlushLength());
        assertEquals(2, math.endFrame());

        // Frame 3 wraps back to slot 0
        assertEquals(0, math.beginFrame());
        assertEquals(0L, math.allocateBufferOffset(16, 4));
        assertEquals(3, math.totalFlushCount() + 1); // after next flush
        assertTrue(math.prepareSingleFlush());
        assertEquals(3, math.totalFlushCount());
        math.endFrame();
    }

    @Test
    void detectsOverflowAndForbidsCoherentBit() {
        ExplicitFlushRingBuffer.RingSliceMath math = new ExplicitFlushRingBuffer.RingSliceMath(128L, 3);
        math.beginFrame();
        assertEquals(0L, math.allocateBufferOffset(100, 16));
        assertThrows(IllegalStateException.class, () -> math.allocateBufferOffset(32, 16));
        assertThrows(IllegalArgumentException.class, () -> math.allocateBufferOffset(4, 3));

        assertThrows(
            IllegalArgumentException.class,
            () -> ExplicitFlushRingBuffer.validateStorageFlags(
                ExplicitFlushRingBuffer.STORAGE_FLAGS | GL44C.GL_MAP_COHERENT_BIT
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ExplicitFlushRingBuffer.validateMapFlags(
                ExplicitFlushRingBuffer.MAP_FLAGS | GL44C.GL_MAP_COHERENT_BIT
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> ExplicitFlushRingBuffer.validateMapFlags(
                GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_WRITE_BIT
            )
        );
    }
}
