package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for Layer 1c {@code TranslucentQuad} (32 bytes, SPEC M1 + §7.3).
 *
 * <pre>
 * w0 = [p0.x:16][p0.y:16]         (same [-8, 24) @ 1/2048 encoding as SubVoxelQuad)
 * w1 = [p0.z:16][e1.x:16]         (e1/e2 signed 16-bit @ 1/2048)
 * w2 = [e1.y:16][e1.z:16]
 * w3 = [e2.x:16][e2.y:16]
 * w4 = [e2.z:16][materialID:16]
 * w5 = [h00:8][h10:8][h01:8][h11:8] (4-corner normalized fluid heights 0..1)
 * w6 = [flow2D:8][u0:6][v0:6][du:6][dv:6] (flow2D = [flowX:4][flowY:4] signed)
 * w7 = [chunkSectionID:20][flags:12]
 * </pre>
 */
public final class TranslucentQuadLayout {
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

    public static final int FLAG_IS_FLUID = 1;
    public static final int FLAG_IS_WATER = 1 << 1;
    public static final int FLAG_DOUBLE_SIDED = 1 << 2;
    public static final int FLAG_EMISSIVE = 1 << 3;

    private TranslucentQuadLayout() {
    }

    public static int encodeHeight8(float normalizedHeight) {
        int raw = Math.round(normalizedHeight * 255.0f);
        return Math.max(0, Math.min(255, raw));
    }

    public static float decodeHeight8(int raw8) {
        return (raw8 & 0xFF) / 255.0f;
    }

    public static int encodeSignedFlow4(float normalizedFlow) {
        int raw = Math.round(normalizedFlow * 7.0f);
        int clamped = Math.max(-7, Math.min(7, raw));
        return clamped & 0xF;
    }

    public static float decodeSignedFlow4(int raw4) {
        int v = raw4 & 0xF;
        if ((v & 0x8) != 0) {
            v |= ~0xF;
        }
        return v / 7.0f;
    }

    public static int encodeUv6(float normalizedUv) {
        int raw = Math.round(normalizedUv * 63.0f);
        return Math.max(0, Math.min(63, raw));
    }

    public static float decodeUv6(int raw6) {
        return (raw6 & 0x3F) / 63.0f;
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
        float h00,
        float h10,
        float h01,
        float h11,
        float flowX,
        float flowY,
        float u0,
        float v0,
        float du,
        float dv,
        int chunkSectionId,
        int flags
    ) {
        int w0 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeP0(p0x), SubVoxelQuadLayout.encodeP0(p0y));
        int w1 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeP0(p0z), SubVoxelQuadLayout.encodeEdge(e1x));
        int w2 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeEdge(e1y), SubVoxelQuadLayout.encodeEdge(e1z));
        int w3 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeEdge(e2x), SubVoxelQuadLayout.encodeEdge(e2y));
        int w4 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeEdge(e2z), materialId);
        int w5 = encodeHeight8(h00)
            | (encodeHeight8(h10) << 8)
            | (encodeHeight8(h01) << 16)
            | (encodeHeight8(h11) << 24);
        int flow2d = encodeSignedFlow4(flowX) | (encodeSignedFlow4(flowY) << 4);
        int w6 = (flow2d & 0xFF)
            | (encodeUv6(u0) << 8)
            | (encodeUv6(v0) << 14)
            | (encodeUv6(du) << 20)
            | (encodeUv6(dv) << 26);
        int w7 = (chunkSectionId & 0xFFFFF) | ((flags & 0xFFF) << 20);

        MemoryUtil.memPutInt(baseAddr + OFFSET_W0, w0);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W1, w1);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W2, w2);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W3, w3);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W4, w4);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W5, w5);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W6, w6);
        MemoryUtil.memPutInt(baseAddr + OFFSET_W7, w7);
    }

    public static float readP0X(long baseAddr) {
        return SubVoxelQuadLayout.decodeP0(MemoryUtil.memGetInt(baseAddr + OFFSET_W0));
    }

    public static float readP0Y(long baseAddr) {
        return SubVoxelQuadLayout.decodeP0(MemoryUtil.memGetInt(baseAddr + OFFSET_W0) >>> 16);
    }

    public static float readP0Z(long baseAddr) {
        return SubVoxelQuadLayout.decodeP0(MemoryUtil.memGetInt(baseAddr + OFFSET_W1));
    }

    public static int readMaterialId(long baseAddr) {
        return (MemoryUtil.memGetInt(baseAddr + OFFSET_W4) >>> 16) & 0xFFFF;
    }

    public static float readHeight(long baseAddr, int cornerIndex) {
        int w5 = MemoryUtil.memGetInt(baseAddr + OFFSET_W5);
        return decodeHeight8(w5 >>> (cornerIndex * 8));
    }

    public static float readFlowX(long baseAddr) {
        return decodeSignedFlow4(MemoryUtil.memGetInt(baseAddr + OFFSET_W6));
    }

    public static float readFlowY(long baseAddr) {
        return decodeSignedFlow4(MemoryUtil.memGetInt(baseAddr + OFFSET_W6) >>> 4);
    }

    public static float readU0(long baseAddr) {
        return decodeUv6(MemoryUtil.memGetInt(baseAddr + OFFSET_W6) >>> 8);
    }

    public static float readV0(long baseAddr) {
        return decodeUv6(MemoryUtil.memGetInt(baseAddr + OFFSET_W6) >>> 14);
    }

    public static float readDu(long baseAddr) {
        return decodeUv6(MemoryUtil.memGetInt(baseAddr + OFFSET_W6) >>> 20);
    }

    public static float readDv(long baseAddr) {
        return decodeUv6(MemoryUtil.memGetInt(baseAddr + OFFSET_W6) >>> 26);
    }

    public static int readChunkSectionId(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_W7) & 0xFFFFF;
    }

    public static int readFlags(long baseAddr) {
        return (MemoryUtil.memGetInt(baseAddr + OFFSET_W7) >>> 20) & 0xFFF;
    }
}
