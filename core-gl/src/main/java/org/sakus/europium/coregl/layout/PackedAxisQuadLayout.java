package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for Layer 1a {@code PackedAxisQuad} (12 bytes).
 *
 * <pre>
 * struct PackedAxisQuad { // 12 bytes, std430
 *     uint posAndSize;     // [x:4][y:4][z:4][w_minus1:4][h_minus1:4][faceDir:3][rotHashFlag:1][flags:8]
 *     uint materialAndUV;  // [materialID:16][uvOffsetPack:16]
 *     uint sectionAndMeta; // [chunkSectionID:20][subFlags:12]
 * };
 * </pre>
 */
public final class PackedAxisQuadLayout {
    public static final int ALIGNMENT = 4;
    public static final int SIZE_BYTES = 12;

    public static final int OFFSET_POS_AND_SIZE = 0;
    public static final int OFFSET_MATERIAL_AND_UV = 4;
    public static final int OFFSET_SECTION_AND_META = 8;

    public static final int FLAG_CUTOUT = 1;
    public static final int UV_ORIENT_FLIP_U = 1;
    public static final int UV_ORIENT_FLIP_V = 2;
    public static final int UV_ORIENT_SWAP_UV = 4;
    public static final int FLAG_LEAF = 1 << 4;
    public static final int FLAG_TINT_TYPE_SHIFT = 5;
    public static final int FLAG_TINT_TYPE_MASK = 0x3;

    public static final int TINT_NONE = 0;
    public static final int TINT_GRASS = 1;
    public static final int TINT_FOLIAGE = 2;
    public static final int TINT_WATER_OTHER = 3;

    private PackedAxisQuadLayout() {
    }

    public static int packFlags(boolean cutout, int uvOrient) {
        return packFlags(cutout, uvOrient, false, TINT_NONE);
    }

    public static int packFlags(boolean cutout, int uvOrient, boolean leaf) {
        return packFlags(cutout, uvOrient, leaf, TINT_NONE);
    }

    public static int packFlags(boolean cutout, int uvOrient, boolean leaf, int tintType) {
        return (cutout ? FLAG_CUTOUT : 0)
            | ((uvOrient & 0x7) << 1)
            | (leaf ? FLAG_LEAF : 0)
            | ((tintType & FLAG_TINT_TYPE_MASK) << FLAG_TINT_TYPE_SHIFT);
    }

    public static int unpackUvOrient(int posAndSize) {
        return (posAndSize >>> 25) & 0x7;
    }

    public static int unpackTintType(int posAndSize) {
        return (posAndSize >>> 29) & FLAG_TINT_TYPE_MASK;
    }

    public static int packQuadLightSubFlags(int skyLight, int blockLight) {
        return 0x100 | ((skyLight & 0xF) << 4) | (blockLight & 0xF);
    }

    public static int packPosAndSize(
        int x,
        int y,
        int z,
        int width,
        int height,
        int faceDir,
        boolean rotHashFlag,
        int flags
    ) {
        int wMinus1 = (width - 1) & 0xF;
        int hMinus1 = (height - 1) & 0xF;
        return (x & 0xF)
            | ((y & 0xF) << 4)
            | ((z & 0xF) << 8)
            | (wMinus1 << 12)
            | (hMinus1 << 16)
            | ((faceDir & 0x7) << 20)
            | ((rotHashFlag ? 1 : 0) << 23)
            | ((flags & 0xFF) << 24);
    }

    public static int packMaterialAndUv(int materialId, int uvOffsetPack) {
        return (materialId & 0xFFFF) | ((uvOffsetPack & 0xFFFF) << 16);
    }

    public static int packSectionAndMeta(int chunkSectionId, int subFlags) {
        return (chunkSectionId & 0xFFFFF) | ((subFlags & 0xFFF) << 20);
    }

    public static void write(long baseAddr, int posAndSize, int materialAndUv, int sectionAndMeta) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_POS_AND_SIZE, posAndSize);
        MemoryUtil.memPutInt(baseAddr + OFFSET_MATERIAL_AND_UV, materialAndUv);
        MemoryUtil.memPutInt(baseAddr + OFFSET_SECTION_AND_META, sectionAndMeta);
    }

    public static void write(
        long baseAddr,
        int x,
        int y,
        int z,
        int width,
        int height,
        int faceDir,
        boolean rotHashFlag,
        int flags,
        int materialId,
        int uvOffsetPack,
        int chunkSectionId,
        int subFlags
    ) {
        write(
            baseAddr,
            packPosAndSize(x, y, z, width, height, faceDir, rotHashFlag, flags),
            packMaterialAndUv(materialId, uvOffsetPack),
            packSectionAndMeta(chunkSectionId, subFlags)
        );
    }

    public static int readPosAndSize(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_POS_AND_SIZE);
    }

    public static int readMaterialAndUv(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_MATERIAL_AND_UV);
    }

    public static int readSectionAndMeta(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_SECTION_AND_META);
    }

    public static int unpackX(int posAndSize) {
        return posAndSize & 0xF;
    }

    public static int unpackY(int posAndSize) {
        return (posAndSize >>> 4) & 0xF;
    }

    public static int unpackZ(int posAndSize) {
        return (posAndSize >>> 8) & 0xF;
    }

    public static int unpackWidth(int posAndSize) {
        return ((posAndSize >>> 12) & 0xF) + 1;
    }

    public static int unpackHeight(int posAndSize) {
        return ((posAndSize >>> 16) & 0xF) + 1;
    }

    public static int unpackFaceDir(int posAndSize) {
        return (posAndSize >>> 20) & 0x7;
    }

    public static boolean unpackRotHashFlag(int posAndSize) {
        return ((posAndSize >>> 23) & 1) != 0;
    }

    public static int unpackFlags(int posAndSize) {
        return (posAndSize >>> 24) & 0xFF;
    }

    public static int unpackMaterialId(int materialAndUv) {
        return materialAndUv & 0xFFFF;
    }

    public static int unpackUvOffsetPack(int materialAndUv) {
        return (materialAndUv >>> 16) & 0xFFFF;
    }

    public static int unpackChunkSectionId(int sectionAndMeta) {
        return sectionAndMeta & 0xFFFFF;
    }

    public static int unpackSubFlags(int sectionAndMeta) {
        return (sectionAndMeta >>> 20) & 0xFFF;
    }
}
