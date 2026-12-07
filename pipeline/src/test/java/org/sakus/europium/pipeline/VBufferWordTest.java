package org.sakus.europium.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VBufferWordTest {

    @Test
    void packsAndUnpacksAllBitFields() {
        int maxCluster = VBufferWord.MAX_VISIBLE_CLUSTERS - 1;
        int maxPrim = VBufferWord.MAX_LOCAL_PRIMS - 1;

        int word = VBufferWord.pack(maxCluster, maxPrim, true);
        assertEquals(maxCluster, VBufferWord.unpackVisibleClusterIdx(word));
        assertEquals(maxPrim, VBufferWord.unpackLocalPrimId(word));
        assertTrue(VBufferWord.unpackFlag(word));

        int zeroWord = VBufferWord.pack(0, 0, false);
        assertEquals(0, zeroWord);
        assertEquals(0, VBufferWord.unpackVisibleClusterIdx(zeroWord));
        assertEquals(0, VBufferWord.unpackLocalPrimId(zeroWord));
        assertFalse(VBufferWord.unpackFlag(zeroWord));

        int midWord = VBufferWord.pack(123_456, 73, true);
        assertEquals(123_456, VBufferWord.unpackVisibleClusterIdx(midWord));
        assertEquals(73, VBufferWord.unpackLocalPrimId(midWord));
        assertTrue(VBufferWord.unpackFlag(midWord));
    }

    @Test
    void enforces24BitClusterAnd7BitPrimitiveLimits() {
        assertTrue(VBufferWord.isValidClusterIndex(0));
        assertTrue(VBufferWord.isValidClusterIndex((1 << 24) - 1));
        assertFalse(VBufferWord.isValidClusterIndex(-1));
        assertFalse(VBufferWord.isValidClusterIndex(1 << 24));

        assertThrows(IllegalArgumentException.class, () -> VBufferWord.pack(-1, 0, false));
        assertThrows(IllegalArgumentException.class, () -> VBufferWord.pack(VBufferWord.MAX_VISIBLE_CLUSTERS, 0, false));
        assertThrows(IllegalArgumentException.class, () -> VBufferWord.pack(0, -1, false));
        assertThrows(IllegalArgumentException.class, () -> VBufferWord.pack(0, VBufferWord.MAX_LOCAL_PRIMS, false));
    }
}
