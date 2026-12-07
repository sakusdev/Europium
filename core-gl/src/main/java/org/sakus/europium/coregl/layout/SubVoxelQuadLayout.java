package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for Layer 1b {@code SubVoxelQuad} (32 bytes, SPEC C1).
 *
 * <pre>
 * w0 = [p0.x:16][p0.y:16]         (unsigned 16-bit: float(raw)/2048.0 - 8.0, range [-8, 24))
 * w1 = [p0.z:16][e1.x:16]         (e1/e2 signed 16-bit: float(int16(raw))/2048.0, range +-16)
 * w2 = [e1.y:16][e1.z:16]
 * w3 = [e2.x:16][e2.y:16]
 * w4 = [e2.z:16][materialID:16]
 * w5 = [u0:10][v0:10][u1:10][tintType:2]
 * w6 = [v1:10][u2:10][v2:10][reserved:2]
 * w7 = [chunkSectionID:20][flags:12]
 * </pre>
 */
public final class SubVoxelQuadLayout {
    public static final int ALIGNMENT = 4;
    public static final int SIZE_BYTES = 32;

    public static final int OFFSET_W0 = 0;
    public static final int OFFSET_W1 = 4;
    public static final int OFFSET_W2 = 8;
    public static final int OFFSET_W3 = 12;
    public static final int OFFSET_W4 = 16;
    public static final int OFFSET_W5 = 20;
    public static final int OFFSET_W6 = 24;
    public static final int OFFSET_W7 = 28;

    public static final float PRECISION_SCALE = 2048.0f;
    public static final float P0_OFFSET = 8.0f;

    public static final int FLAG_CUTOUT = 1;
    public static final int FLAG_DOUBLE_SIDED = 1 << 1;
    public static final int FLAG_EMISSIVE = 1 << 2;
    public static final int FLAG_NO_SHADE = 1 << 3;
    public static final int W6_FLAG_HAS_QUAD_LIGHT = 1 << 30;

    private SubVoxelQuadLayout() {
    }

    public static int packFlagsWithLight(int baseFlags4, int skyLight, int blockLight) {
        return (baseFlags4 & 0xF) | ((blockLight & 0xF) << 4) | ((skyLight & 0xF) << 8);
    }

    public static int encodeP0(float value) {
        int raw = Math.round((value + P0_OFFSET) * PRECISION_SCALE);
        return Math.max(0, Math.min(0xFFFF, raw));
    }

    public static float decodeP0(int raw16) {
        return (raw16 & 0xFFFF) / PRECISION_SCALE - P0_OFFSET;
    }

    public static int encodeEdge(float value) {
        int raw = Math.round(value * PRECISION_SCALE);
        int clamped = Math.max(-32768, Math.min(32767, raw));
        return clamped & 0xFFFF;
    }

    public static float decodeEdge(int raw16) {
        return ((short) (raw16 & 0xFFFF)) / PRECISION_SCALE;
    }

    public static int encodeUv10(float normalizedUv) {
        int raw = Math.round(normalizedUv * 1023.0f);
        return Math.max(0, Math.min(1023, raw));
    }

    public static float decodeUv10(int raw10) {
        return (raw10 & 0x3FF) / 1023.0f;
    }

    public static int packHalfPair(int low16, int high16) {
        return (low16 & 0xFFFF) | ((high16 & 0xFFFF) << 16);
    }

    public static void write(
        long baseAddr,
        float p0x,
        float p0y,
        float p0z,
        float e1x,
        float e1y,
        float e1z,
        float e2x,
        float e2y,
        float e2z,
        int materialId,
        float u0,
        float v0,
        float u1,
        float v1,
        float u2,
        float v2,
        int tintType,
        int chunkSectionId,
        int flags
    ) {
        int w0 = packHalfPair(encodeP0(p0x), encodeP0(p0y));
        int w1 = packHalfPair(encodeP0(p0z), encodeEdge(e1x));
        int w2 = packHalfPair(encodeEdge(e1y), encodeEdge(e1z));
        int w3 = packHalfPair(encodeEdge(e2x), encodeEdge(e2y));
        int w4 = packHalfPair(encodeEdge(e2z), materialId);
        int w5 = (encodeUv10(u0) & 0x3FF)
            | ((encodeUv10(v0) & 0x3FF) << 10)
            | ((encodeUv10(u1) & 0x3FF) << 20)
            | ((tintType & 0x3) << 30);
        int w6 = (encodeUv10(v1) & 0x3FF)
            | ((encodeUv10(u2) & 0x3FF) << 10)
            | ((encodeUv10(v2) & 0x3FF) << 20);
        int w7 = (chunkSectionId & 0xFFFFF) | ((flags & 0xFFF) << 20);
        writeWords(baseAddr, w0, w1, w2, w3, w4, w5, w6, w7);
    }

    public static void writeWords(
        long baseAddr,
        int w0,
        int w1,
        int w2,
        int w3,
        int w4,
        int w5,
        int w6,
        int w7
    ) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_W0, w0);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W1, w1);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W2, w2);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W3, w3);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W4, w4);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W5, w5);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W6, w6);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W7, w7);
    }

    public static int readWord(long baseAddr, int offset) {
        return MemoryUtil.memGetInt(baseAddr + offset);
    }

    public static float readP0X(long baseAddr) {
        return decodeP0(readWord(baseAddr, OFFSET_W0));
    }

    public static float readP0Y(long baseAddr) {
        return decodeP0(readWord(baseAddr, OFFSET_W0) >>> 16);
    }

    public static float readP0Z(long baseAddr) {
        return decodeP0(readWord(baseAddr, OFFSET_W1));
    }

    public static float readE1X(long baseAddr) {
        return decodeEdge(readWord(baseAddr, OFFSET_W1) >>> 16);
    }

    public static float readE1Y(long baseAddr) {
        return decodeEdge(readWord(baseAddr, OFFSET_W2));
    }

    public static float readE1Z(long baseAddr) {
        return decodeEdge(readWord(baseAddr, OFFSET_W2) >>> 16);
    }

    public static float readE2X(long baseAddr) {
        return decodeEdge(readWord(baseAddr, OFFSET_W3));
    }

    public static float readE2Y(long baseAddr) {
        return decodeEdge(readWord(baseAddr, OFFSET_W3) >>> 16);
    }

    public static float readE2Z(long baseAddr) {
        return decodeEdge(readWord(baseAddr, OFFSET_W4));
    }

    public static int readMaterialId(long baseAddr) {
        return (readWord(baseAddr, OFFSET_W4) >>> 16) & 0xFFFF;
    }

    public static float readU0(long baseAddr) {
        return decodeUv10(readWord(baseAddr, OFFSET_W5));
    }

    public static float readV0(long baseAddr) {
        return decodeUv10(readWord(baseAddr, OFFSET_W5) >>> 10);
    }

    public static float readU1(long baseAddr) {
        return decodeUv10(readWord(baseAddr, OFFSET_W5) >>> 20);
    }

    public static int readTintType(long baseAddr) {
        return (readWord(baseAddr, OFFSET_W5) >>> 30) & 0x3;
    }

    public static float readV1(long baseAddr) {
        return decodeUv10(readWord(baseAddr, OFFSET_W6));
    }

    public static float readU2(long baseAddr) {
        return decodeUv10(readWord(baseAddr, OFFSET_W6) >>> 10);
    }

    public static float readV2(long baseAddr) {
        return decodeUv10(readWord(baseAddr, OFFSET_W6) >>> 20);
    }

    public static int readChunkSectionId(long baseAddr) {
        return readWord(baseAddr, OFFSET_W7) & 0xFFFFF;
    }

    public static int readFlags(long baseAddr) {
        return (readWord(baseAddr, OFFSET_W7) >>> 20) & 0xFFF;
    }
}
