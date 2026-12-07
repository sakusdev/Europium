package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for {@code SectionInfo} (16 bytes, SPEC C3 + C5).
 *
 * <pre>
 * struct SectionInfo { // 16 bytes, std430 (ivec3 aligns to 16B)
 *     ivec3 origin;    // offset 0 (section origin in block coords: sectionCoord * 16)
 *     uint  lightEntry;// offset 12: bit31=1 -> pageIdx[30..0], bit31=0 -> [sky:4][block:4]
 * };
 * </pre>
 */
public final class SectionInfoLayout {
    public static final int ALIGNMENT = 16;
    public static final int SIZE_BYTES = 16;

    public static final int OFFSET_ORIGIN_X = 0;
    public static final int OFFSET_ORIGIN_Y = 4;
    public static final int OFFSET_ORIGIN_Z = 8;
    public static final int OFFSET_LIGHT_ENTRY = 12;

    public static final int LIGHT_PAGE_FLAG = 0x8000_0000;
    public static final int LIGHT_PAGE_INDEX_MASK = 0x7FFF_FFFF;

    public static final int PAGE_VOXELS = 4096;
    public static final int PAGE_BYTES = 4096;
    public static final int PAGE_UINTS = 1024;

    private SectionInfoLayout() {
    }

    public static int voxelIndex(int lx, int ly, int lz) {
        return ((ly & 0xF) << 8) | ((lz & 0xF) << 4) | (lx & 0xF);
    }

    public static byte packLightByte(int skyLight, int blockLight) {
        return (byte) (((skyLight & 0xF) << 4) | (blockLight & 0xF));
    }

    public static int decodeSkyFromByte(byte packedLightByte) {
        return (packedLightByte >>> 4) & 0xF;
    }

    public static int decodeBlockFromByte(byte packedLightByte) {
        return packedLightByte & 0xF;
    }

    public static int encodePageLightEntry(int pageIndex) {
        if (pageIndex < 0) {
            throw new IllegalArgumentException("pageIndex must be >= 0, got " + pageIndex);
        }
        return LIGHT_PAGE_FLAG | (pageIndex & LIGHT_PAGE_INDEX_MASK);
    }

    public static int encodeUniformLightEntry(int skyLight, int blockLight) {
        return ((skyLight & 0xF) << 4) | (blockLight & 0xF);
    }

    public static boolean isPageAllocated(int lightEntry) {
        return (lightEntry & LIGHT_PAGE_FLAG) != 0;
    }

    public static int decodePageIndex(int lightEntry) {
        return lightEntry & LIGHT_PAGE_INDEX_MASK;
    }

    public static int decodeSkyLight(int lightEntry) {
        return (lightEntry >>> 4) & 0xF;
    }

    public static int decodeBlockLight(int lightEntry) {
        return lightEntry & 0xF;
    }

    public static void write(long baseAddr, int originBlockX, int originBlockY, int originBlockZ, int lightEntry) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_ORIGIN_X, originBlockX);
        MemoryUtil.memPutInt(baseAddr + OFFSET_ORIGIN_Y, originBlockY);
        MemoryUtil.memPutInt(baseAddr + OFFSET_ORIGIN_Z, originBlockZ);
        MemoryUtil.memPutInt(baseAddr + OFFSET_LIGHT_ENTRY, lightEntry);
    }

    public static int readOriginX(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_ORIGIN_X);
    }

    public static int readOriginY(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_ORIGIN_Y);
    }

    public static int readOriginZ(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_ORIGIN_Z);
    }

    public static int readLightEntry(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_LIGHT_ENTRY);
    }
}
