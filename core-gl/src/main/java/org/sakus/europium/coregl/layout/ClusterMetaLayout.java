package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for {@code ClusterMeta} (32 bytes, SPEC C5 + §7).
 *
 * <pre>
 * struct ClusterMeta { // 32 bytes, std430
 *     uint  layerAndFlags;   // [layerID:3][faceDir:3][primCount_minus1:7][flags:19]
 *     uint  primitiveOffset; // offset 4
 *     uint  instanceOrChunk; // offset 8
 *     uint  normalConePack;  // offset 12
 *     float aabbMinX;        // offset 16 (scalar floats avoid std430 vec3 16B padding)
 *     float aabbMinY;        // offset 20
 *     float aabbMinZ;        // offset 24
 *     uint  aabbExtentPack;  // offset 28: [dx:10][dy:10][dz:10][pad:2] in 1/32 block units
 * };
 * </pre>
 */
public final class ClusterMetaLayout {
    public static final int ALIGNMENT = 4;
    public static final int SIZE_BYTES = 32;

    public static final int OFFSET_LAYER_AND_FLAGS = 0;
    public static final int OFFSET_PRIMITIVE_OFFSET = 4;
    public static final int OFFSET_INSTANCE_OR_CHUNK = 8;
    public static final int OFFSET_NORMAL_CONE_PACK = 12;
    public static final int OFFSET_AABB_MIN_X = 16;
    public static final int OFFSET_AABB_MIN_Y = 20;
    public static final int OFFSET_AABB_MIN_Z = 24;
    public static final int OFFSET_AABB_EXTENT_PACK = 28;

    public static final float EXTENT_QUANT_SCALE = 32.0f;
    public static final int EXTENT_MAX_UNITS = 1023;

    /** Flag bits passed unshifted into {@link #packLayerAndFlags(int, int, int, int)} (stored at bits [31..13]). */
    public static final int FLAG_CUTOUT = 1;           // bit 13
    public static final int FLAG_ACTIVE = 1 << 1;      // bit 14
    public static final int FLAG_HAS_FACE_DIR = 1 << 2; // bit 15
    public static final int FLAG_LEAF_CUTOUT = 1 << 3; // bit 16

    private ClusterMetaLayout() {
    }

    public static int packLayerAndFlags(int layerId, int faceDir, int primCount, int flags) {
        int primMinus1 = Math.max(0, Math.min(127, primCount - 1));
        return (layerId & 0x7)
            | ((faceDir & 0x7) << 3)
            | ((primMinus1 & 0x7F) << 6)
            | ((flags & 0x7FFFF) << 13);
    }

    public static int encodeExtentUnits(float extentBlocks) {
        if (extentBlocks <= 0.0f) {
            return 0;
        }
        int units = (int) Math.ceil(extentBlocks * EXTENT_QUANT_SCALE);
        return Math.min(EXTENT_MAX_UNITS, units);
    }

    public static float decodeExtentBlocks(int units) {
        return (units & 0x3FF) / EXTENT_QUANT_SCALE;
    }

    public static int packAabbExtent(float dx, float dy, float dz) {
        return encodeExtentUnits(dx)
            | (encodeExtentUnits(dy) << 10)
            | (encodeExtentUnits(dz) << 20);
    }

    public static void write(
        long baseAddr,
        int layerAndFlags,
        int primitiveOffset,
        int instanceOrChunk,
        int normalConePack,
        float aabbMinX,
        float aabbMinY,
        float aabbMinZ,
        int aabbExtentPack
    ) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_LAYER_AND_FLAGS, layerAndFlags);
        MemoryUtil.memPutInt(baseAddr + OFFSET_PRIMITIVE_OFFSET, primitiveOffset);
        MemoryUtil.memPutInt(baseAddr + OFFSET_INSTANCE_OR_CHUNK, instanceOrChunk);
        MemoryUtil.memPutInt(baseAddr + OFFSET_NORMAL_CONE_PACK, normalConePack);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_AABB_MIN_X, aabbMinX);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_AABB_MIN_Y, aabbMinY);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_AABB_MIN_Z, aabbMinZ);
        MemoryUtil.memPutInt(baseAddr + OFFSET_AABB_EXTENT_PACK, aabbExtentPack);
    }

    public static int readLayerId(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_LAYER_AND_FLAGS) & 0x7;
    }

    public static int readFaceDir(long baseAddr) {
        return (MemoryUtil.memGetInt(baseAddr + OFFSET_LAYER_AND_FLAGS) >>> 3) & 0x7;
    }

    public static int readPrimCount(long baseAddr) {
        return ((MemoryUtil.memGetInt(baseAddr + OFFSET_LAYER_AND_FLAGS) >>> 6) & 0x7F) + 1;
    }

    public static int readFlags(long baseAddr) {
        return (MemoryUtil.memGetInt(baseAddr + OFFSET_LAYER_AND_FLAGS) >>> 13) & 0x7FFFF;
    }

    public static int readPrimitiveOffset(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_PRIMITIVE_OFFSET);
    }

    public static int readInstanceOrChunk(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_INSTANCE_OR_CHUNK);
    }

    public static int readNormalConePack(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_NORMAL_CONE_PACK);
    }

    public static float readAabbMinX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_AABB_MIN_X);
    }

    public static float readAabbMinY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_AABB_MIN_Y);
    }

    public static float readAabbMinZ(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_AABB_MIN_Z);
    }

    public static int readAabbExtentPack(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_AABB_EXTENT_PACK);
    }

    public static float readExtentX(long baseAddr) {
        return decodeExtentBlocks(readAabbExtentPack(baseAddr));
    }

    public static float readExtentY(long baseAddr) {
        return decodeExtentBlocks(readAabbExtentPack(baseAddr) >>> 10);
    }

    public static float readExtentZ(long baseAddr) {
        return decodeExtentBlocks(readAabbExtentPack(baseAddr) >>> 20);
    }
}
