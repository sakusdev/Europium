package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for {@code MaterialEntry} (48 bytes, 16-byte aligned).
 *
 * <pre>
 * struct MaterialEntry { // 48 bytes, std430
 *     uint  bucketID;    // offset 0
 *     uint  baseLayer;   // offset 4
 *     uint  frameCount;  // offset 8
 *     float frameTime;   // offset 12
 *     uint  pbrFlags;    // offset 16
 *     float alphaCutoff; // offset 20
 *     uint  tintPacked;  // offset 24
 *     uint  _pad0;       // offset 28
 *     vec4  atlasUvRect; // offset 32 (uMin, vMin, uSpan, vSpan)
 * };
 * </pre>
 */
public final class MaterialEntryLayout {
    public static final int ALIGNMENT = 16;
    public static final int SIZE_BYTES = 48;

    public static final int PBR_FLAG_ARRAY_BACKED = 1;
    public static final int PBR_FLAG_BC7 = 1 << 1;
    public static final int PBR_FLAG_INTERPOLATED_ANIM = 1 << 2;
    public static final int BUCKET_LEGACY_ATLAS = 0xFFFF;

    public static final int OFFSET_BUCKET_ID = 0;
    public static final int OFFSET_BASE_LAYER = 4;
    public static final int OFFSET_FRAME_COUNT = 8;
    public static final int OFFSET_FRAME_TIME = 12;
    public static final int OFFSET_PBR_FLAGS = 16;
    public static final int OFFSET_ALPHA_CUTOFF = 20;
    public static final int OFFSET_TINT_PACKED = 24;
    public static final int OFFSET_PAD0 = 28;
    public static final int OFFSET_ATLAS_UV_RECT = 32;

    private MaterialEntryLayout() {
    }

    public static void write(
        long baseAddr,
        int bucketId,
        int baseLayer,
        int frameCount,
        float frameTime,
        int pbrFlags,
        float alphaCutoff,
        int tintPacked,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan
    ) {
        MemoryUtil.memPutInt(baseAddr + OFFSET_BUCKET_ID, bucketId);
        MemoryUtil.memPutInt(baseAddr + OFFSET_BASE_LAYER, baseLayer);
        MemoryUtil.memPutInt(baseAddr + OFFSET_FRAME_COUNT, frameCount);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_FRAME_TIME, frameTime);
        MemoryUtil.memPutInt(baseAddr + OFFSET_PBR_FLAGS, pbrFlags);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ALPHA_CUTOFF, alphaCutoff);
        MemoryUtil.memPutInt(baseAddr + OFFSET_TINT_PACKED, tintPacked);
        MemoryUtil.memPutInt(baseAddr + OFFSET_PAD0, 0);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ATLAS_UV_RECT, uMin);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ATLAS_UV_RECT + 4, vMin);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ATLAS_UV_RECT + 8, uSpan);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ATLAS_UV_RECT + 12, vSpan);
    }

    public static int readBucketId(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_BUCKET_ID);
    }

    public static int readBaseLayer(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_BASE_LAYER);
    }

    public static int readFrameCount(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_FRAME_COUNT);
    }

    public static float readFrameTime(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_FRAME_TIME);
    }

    public static int readPbrFlags(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_PBR_FLAGS);
    }

    public static float readAlphaCutoff(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ALPHA_CUTOFF);
    }

    public static int readTintPacked(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_TINT_PACKED);
    }

    public static int readPad0(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_PAD0);
    }

    public static float readAtlasUMin(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ATLAS_UV_RECT);
    }

    public static float readAtlasVMin(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ATLAS_UV_RECT + 4);
    }

    public static float readAtlasUSpan(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ATLAS_UV_RECT + 8);
    }

    public static float readAtlasVSpan(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ATLAS_UV_RECT + 12);
    }
}
