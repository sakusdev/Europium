package org.sakus.europium.coregl.layout;

import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap {@code std430} layout for Flywheel {@code KineticInstance} (64 bytes, SPEC M3).
 *
 * <pre>
 * struct KineticInstance { // 64 bytes, std430
 *     vec3  localPos;       uint sectionID;     // 0..15
 *     vec3  rotAxis;        float angularVel;   // 16..31
 *     float basePhase;      int   baseTick;     // 32..39
 *     float prevAngularVel; uint  meshletBase;  // 40..47
 *     uint  materialID;     uint  lightPacked;  // 48..55
 *     uint  flags;          uint  _pad;         // 56..63
 * };
 * </pre>
 */
public final class KineticInstanceLayout {
    public static final int ALIGNMENT = 16;
    public static final int SIZE_BYTES = 64;

    public static final int OFFSET_LOCAL_POS = 0;
    public static final int OFFSET_SECTION_ID = 12;
    public static final int OFFSET_ROT_AXIS = 16;
    public static final int OFFSET_ANGULAR_VEL = 28;
    public static final int OFFSET_BASE_PHASE = 32;
    public static final int OFFSET_BASE_TICK = 36;
    public static final int OFFSET_PREV_ANGULAR_VEL = 40;
    public static final int OFFSET_MESHLET_BASE = 44;
    public static final int OFFSET_MATERIAL_ID = 48;
    public static final int OFFSET_LIGHT_PACKED = 52;
    public static final int OFFSET_FLAGS = 56;
    public static final int OFFSET_PAD = 60;

    public static final float TWO_PI = (float) (Math.PI * 2.0);

    private KineticInstanceLayout() {
    }

    /**
     * Computes instantaneous rotation phase using integer tick delta to prevent long-session float drift (M3).
     */
    public static float computePhase(
        float basePhase,
        float angularVel,
        int baseTick,
        int currTick,
        float partialTick
    ) {
        double dt = (double) (currTick - baseTick) + (double) partialTick;
        double raw = (double) basePhase + (double) angularVel * dt;
        double wrapped = raw % (Math.PI * 2.0);
        if (wrapped < 0.0) {
            wrapped += Math.PI * 2.0;
        }
        return (float) wrapped;
    }

    public static void write(
        long baseAddr,
        float localX,
        float localY,
        float localZ,
        int sectionId,
        float axisX,
        float axisY,
        float axisZ,
        float angularVel,
        float basePhase,
        int baseTick,
        float prevAngularVel,
        int meshletBase,
        int materialId,
        int lightPacked,
        int flags
    ) {
        MemoryUtil.memPutFloat(baseAddr + OFFSET_LOCAL_POS, localX);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_LOCAL_POS + 4, localY);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_LOCAL_POS + 8, localZ);
        MemoryUtil.memPutInt(baseAddr + OFFSET_SECTION_ID, sectionId);

        MemoryUtil.memPutFloat(baseAddr + OFFSET_ROT_AXIS, axisX);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ROT_AXIS + 4, axisY);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ROT_AXIS + 8, axisZ);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_ANGULAR_VEL, angularVel);

        MemoryUtil.memPutFloat(baseAddr + OFFSET_BASE_PHASE, basePhase);
        MemoryUtil.memPutInt(baseAddr + OFFSET_BASE_TICK, baseTick);
        MemoryUtil.memPutFloat(baseAddr + OFFSET_PREV_ANGULAR_VEL, prevAngularVel);
        MemoryUtil.memPutInt(baseAddr + OFFSET_MESHLET_BASE, meshletBase);

        MemoryUtil.memPutInt(baseAddr + OFFSET_MATERIAL_ID, materialId);
        MemoryUtil.memPutInt(baseAddr + OFFSET_LIGHT_PACKED, lightPacked);
        MemoryUtil.memPutInt(baseAddr + OFFSET_FLAGS, flags);
        MemoryUtil.memPutInt(baseAddr + OFFSET_PAD, 0);
    }

    public static float readLocalPosX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_LOCAL_POS);
    }

    public static float readLocalPosY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_LOCAL_POS + 4);
    }

    public static float readLocalPosZ(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_LOCAL_POS + 8);
    }

    public static int readSectionId(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_SECTION_ID);
    }

    public static float readRotAxisX(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ROT_AXIS);
    }

    public static float readRotAxisY(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ROT_AXIS + 4);
    }

    public static float readRotAxisZ(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ROT_AXIS + 8);
    }

    public static float readAngularVel(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_ANGULAR_VEL);
    }

    public static float readBasePhase(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_BASE_PHASE);
    }

    public static int readBaseTick(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_BASE_TICK);
    }

    public static float readPrevAngularVel(long baseAddr) {
        return MemoryUtil.memGetFloat(baseAddr + OFFSET_PREV_ANGULAR_VEL);
    }

    public static int readMeshletBase(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_MESHLET_BASE);
    }

    public static int readMaterialId(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_MATERIAL_ID);
    }

    public static int readLightPacked(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_LIGHT_PACKED);
    }

    public static int readFlags(long baseAddr) {
        return MemoryUtil.memGetInt(baseAddr + OFFSET_FLAGS);
    }
}
