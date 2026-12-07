package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for 2-level 1-bit voxel section occupancy mask (520 bytes, SPEC C6 + §7).
 * Applies identically to {@code SolidMask} and {@code ApproxMask}.
 *
 * <pre>
 * struct VoxelSectionMask { // 520 bytes, std430 (uvec2 align=8)
 *     uvec2 summary;        // offset 0   (8B: bit i = Morton(bx,by,bz) brick non-empty)
 *     uvec2 bricks[64];     // offset 8   (512B: 64 x 64-bit Morton masks for 4x4x4 bricks)
 * };
 * </pre>
 */
public final class VoxelSectionMaskLayout {
    public static final int ALIGNMENT = 8;
    public static final int BRICK_COUNT = 64;
    public static final int OFFSET_SUMMARY = 0;
    public static final int OFFSET_BRICKS = 8;
    public static final int BRICK_STRIDE_BYTES = 8;
    public static final int SIZE_BYTES = OFFSET_BRICKS + BRICK_COUNT * BRICK_STRIDE_BYTES; // 520 bytes

    private VoxelSectionMaskLayout() {
    }

    /**
     * Computes 6-bit 3D Morton code for local coordinates in {@code [0, 3]^3}.
     */
    public static int morton4x4x4(int x, int y, int z) {
        int mx = spreadBits2(x & 0x3);
        int my = spreadBits2(y & 0x3);
        int mz = spreadBits2(z & 0x3);
        return mx | (my << 1) | (mz << 2);
    }

    private static int spreadBits2(int v) {
        return (v & 1) | ((v & 2) << 2);
    }

    public static void clear(long baseAddr) {
        MemoryUtil.memSet(baseAddr, 0, SIZE_BYTES);
    }

    public static long readSummaryMask(long baseAddr) {
        int lo = MemoryUtil.memGetInt(baseAddr + OFFSET_SUMMARY);
        int hi = MemoryUtil.memGetInt(baseAddr + OFFSET_SUMMARY + 4);
        return (Integer.toUnsignedLong(hi) << 32) | Integer.toUnsignedLong(lo);
    }

    public static void writeSummaryMask(long baseAddr, long mask64) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_SUMMARY, (int) mask64);
        MemoryUtil.memPutInt(baseAddr + OFFSET_SUMMARY + 4, (int) (mask64 >>> 32));
    }

    public static long readBrickMask(long baseAddr, int brickMortonIndex) {
        long addr = baseAddr + OFFSET_BRICKS + ((long) brickMortonIndex * BRICK_STRIDE_BYTES);
        int lo = MemoryUtil.memGetInt(addr);
        int hi = MemoryUtil.memGetInt(addr + 4);
        return (Integer.toUnsignedLong(hi) << 32) | Integer.toUnsignedLong(lo);
    }

    public static void writeBrickMask(long baseAddr, int brickMortonIndex, long mask64) {
        long addr = baseAddr + OFFSET_BRICKS + ((long) brickMortonIndex * BRICK_STRIDE_BYTES);
        MemoryUtil.memPutInt(addr, (int) mask64);
        MemoryUtil.memPutInt(addr + 4, (int) (mask64 >>> 32));
    }

    /**
     * Sets or clears a voxel at section-local {@code (lx, ly, lz) in [0, 15]^3}
     * and updates both the brick detail mask and coarse summary bit.
     */
    public static void setVoxel(long baseAddr, int lx, int ly, int lz, boolean occupied) {
        int brickIdx = morton4x4x4(lx >>> 2, ly >>> 2, lz >>> 2);
        int cellIdx = morton4x4x4(lx & 0x3, ly & 0x3, lz & 0x3);
        long bit = 1L << cellIdx;
        long brickMask = readBrickMask(baseAddr, brickIdx);
        long updatedBrick = occupied ? (brickMask | bit) : (brickMask & ~bit);
        writeBrickMask(baseAddr, brickIdx, updatedBrick);

        long summaryBit = 1L << brickIdx;
        long summary = readSummaryMask(baseAddr);
        long updatedSummary = (updatedBrick != 0L) ? (summary | summaryBit) : (summary & ~summaryBit);
        writeSummaryMask(baseAddr, updatedSummary);
    }

    public static boolean getVoxel(long baseAddr, int lx, int ly, int lz) {
        int brickIdx = morton4x4x4(lx >>> 2, ly >>> 2, lz >>> 2);
        int cellIdx = morton4x4x4(lx & 0x3, ly & 0x3, lz & 0x3);
        return (readBrickMask(baseAddr, brickIdx) & (1L << cellIdx)) != 0L;
    }
}
