package org.sakus.europium.bridge.meshing;

import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;
import org.sakus.europium.coregl.layout.SubVoxelQuadLayout;

/**
 * Pure Java Layer 1a ({@link PackedAxisQuadLayout}, 12B) vs Layer 1b ({@link SubVoxelQuadLayout}, 32B C1)
 * static quad classifier (SPEC §5 + C1 + C5).
 *
 * <p>Has zero dependencies on Minecraft, Sodium, or OpenGL context state so it can execute safely on
 * Sodium meshing workers and in standalone JUnit tests.
 */
public final class SectionQuadClassifier {
    public static final int KIND_SKIPPED = 0;
    public static final int KIND_PACKED_AXIS = 1;
    public static final int KIND_SUB_VOXEL = 2;

    public static final int FACE_NEG_Y = 0;
    public static final int FACE_POS_Y = 1;
    public static final int FACE_NEG_Z = 2;
    public static final int FACE_POS_Z = 3;
    public static final int FACE_NEG_X = 4;
    public static final int FACE_POS_X = 5;

    private static final float POS_EPS = 1e-4f;
    private static final float UV_EPS = 1e-3f;
    private static final float NORMAL_LEN_SQ_EPS = 1e-10f;
    private static final float MIN_P0 = -8.0f;
    private static final float MAX_P0 = 23.99951171875f; // 65535 / 2048.0 - 8.0
    private static final float MAX_EDGE = 15.99951171875f; // 32767 / 2048.0

    private SectionQuadClassifier() {
    }

    /**
     * Consumer receiving encoded off-heap quad words without heap allocation.
     */
    public interface QuadSink {
        void acceptPackedAxis(
            int posAndSize,
            int materialAndUv,
            int sectionAndMeta,
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ,
            int faceDir,
            boolean cutout
        );

        void acceptSubVoxel(
            int w0,
            int w1,
            int w2,
            int w3,
            int w4,
            int w5,
            int w6,
            int w7,
            float minX,
            float minY,
            float minZ,
            float maxX,
            float maxY,
            float maxZ,
            boolean cutout
        );
    }

    /**
     * Classifies a CCW quad {@code (v0 -> v1 -> v2 -> v3)} with normalized sprite UVs {@code [0, 1]}
     * into either Layer 1a {@code PackedAxisQuad} or Layer 1b {@code SubVoxelQuad}.
     *
     * @return {@link #KIND_PACKED_AXIS}, {@link #KIND_SUB_VOXEL}, or {@link #KIND_SKIPPED} if degenerate.
     */
    public static int classifyAndEmit(
        float x0, float y0, float z0, float u0, float v0,
        float x1, float y1, float z1, float u1, float v1,
        float x2, float y2, float z2, float u2, float v2,
        float x3, float y3, float z3, float u3, float v3,
        int materialId,
        int chunkSectionId,
        int tintType,
        boolean cutout,
        boolean doubleSided,
        boolean emissive,
        boolean noShade,
        QuadSink sink
    ) {
        return classifyAndEmit(
            x0, y0, z0, u0, v0,
            x1, y1, z1, u1, v1,
            x2, y2, z2, u2, v2,
            x3, y3, z3, u3, v3,
            materialId,
            chunkSectionId,
            tintType,
            cutout,
            doubleSided,
            emissive,
            noShade,
            0,
            0,
            false,
            sink
        );
    }

    /**
     * Classifies a CCW quad {@code (v0 -> v1 -> v2 -> v3)} with normalized sprite UVs {@code [0, 1]}
     * and per-quad light into either Layer 1a {@code PackedAxisQuad} or Layer 1b {@code SubVoxelQuad}.
     *
     * @return {@link #KIND_PACKED_AXIS}, {@link #KIND_SUB_VOXEL}, or {@link #KIND_SKIPPED} if degenerate.
     */
    public static int classifyAndEmit(
        float x0, float y0, float z0, float u0, float v0,
        float x1, float y1, float z1, float u1, float v1,
        float x2, float y2, float z2, float u2, float v2,
        float x3, float y3, float z3, float u3, float v3,
        int materialId,
        int chunkSectionId,
        int tintType,
        boolean cutout,
        boolean doubleSided,
        boolean emissive,
        boolean noShade,
        int skyLight,
        int blockLight,
        boolean hasQuadLight,
        QuadSink sink
    ) {
        return classifyAndEmit(
            x0, y0, z0, u0, v0,
            x1, y1, z1, u1, v1,
            x2, y2, z2, u2, v2,
            x3, y3, z3, u3, v3,
            materialId,
            chunkSectionId,
            tintType,
            cutout,
            doubleSided,
            emissive,
            noShade,
            skyLight,
            blockLight,
            hasQuadLight,
            false,
            sink
        );
    }

    /**
     * Classifies a CCW quad {@code (v0 -> v1 -> v2 -> v3)} with normalized sprite UVs {@code [0, 1]},
     * per-quad light, and optional leaf tag into either Layer 1a {@code PackedAxisQuad} or Layer 1b
     * {@code SubVoxelQuad}.
     *
     * @return {@link #KIND_PACKED_AXIS}, {@link #KIND_SUB_VOXEL}, or {@link #KIND_SKIPPED} if degenerate.
     */
    public static int classifyAndEmit(
        float x0, float y0, float z0, float u0, float v0,
        float x1, float y1, float z1, float u1, float v1,
        float x2, float y2, float z2, float u2, float v2,
        float x3, float y3, float z3, float u3, float v3,
        int materialId,
        int chunkSectionId,
        int tintType,
        boolean cutout,
        boolean doubleSided,
        boolean emissive,
        boolean noShade,
        int skyLight,
        int blockLight,
        boolean hasQuadLight,
        boolean leaf,
        QuadSink sink
    ) {
        // Compute outward normal from CCW loop v0 -> v1 -> v2 -> v3: (v1 - v0) x (v3 - v0)
        float e1x = x1 - x0;
        float e1y = y1 - y0;
        float e1z = z1 - z0;
        float e2x = x3 - x0;
        float e2y = y3 - y0;
        float e2z = z3 - z0;

        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float normSq = nx * nx + ny * ny + nz * nz;

        // Handle triangle-as-quad encodings where v3 == v0 or v2 == v3
        if (normSq < NORMAL_LEN_SQ_EPS) {
            e1x = x1 - x0;
            e1y = y1 - y0;
            e1z = z1 - z0;
            e2x = x2 - x0;
            e2y = y2 - y0;
            e2z = z2 - z0;
            nx = e1y * e2z - e1z * e2y;
            ny = e1z * e2x - e1x * e2z;
            nz = e1x * e2y - e1y * e2x;
            normSq = nx * nx + ny * ny + nz * nz;
            if (normSq < NORMAL_LEN_SQ_EPS) {
                return KIND_SKIPPED;
            }
            // Promote (v0, v1, v2) triangle basis
            x3 = x2;
            y3 = y2;
            z3 = z2;
            u3 = u2;
            v3 = v2;
        }

        float minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
        float minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
        float minZ = Math.min(Math.min(z0, z1), Math.min(z2, z3));
        float maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
        float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
        float maxZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));

        if (!doubleSided && !emissive && !noShade) {
            int axisResult = tryEmitPackedAxis(
                x0, y0, z0, u0, v0,
                x1, y1, z1, u1, v1,
                x2, y2, z2, u2, v2,
                x3, y3, z3, u3, v3,
                nx, ny, nz,
                minX, minY, minZ, maxX, maxY, maxZ,
                materialId, chunkSectionId, tintType, cutout, leaf,
                skyLight, blockLight, hasQuadLight, sink
            );
            if (axisResult == KIND_PACKED_AXIS) {
                return KIND_PACKED_AXIS;
            }
        }

        // Layer 1b SubVoxelQuad (32B C1): clamp/validate p0 in [-8, 24) and e1/e2 in [-16, 16)
        if (!inP0Range(x0) || !inP0Range(y0) || !inP0Range(z0)
            || !inEdgeRange(e1x) || !inEdgeRange(e1y) || !inEdgeRange(e1z)
            || !inEdgeRange(e2x) || !inEdgeRange(e2y) || !inEdgeRange(e2z)) {
            return KIND_SKIPPED;
        }

        int baseFlags4 = (cutout ? SubVoxelQuadLayout.FLAG_CUTOUT : 0)
            | (doubleSided ? SubVoxelQuadLayout.FLAG_DOUBLE_SIDED : 0)
            | (emissive ? SubVoxelQuadLayout.FLAG_EMISSIVE : 0)
            | (noShade ? SubVoxelQuadLayout.FLAG_NO_SHADE : 0);
        int flags12 = hasQuadLight
            ? SubVoxelQuadLayout.packFlagsWithLight(baseFlags4, skyLight, blockLight)
            : baseFlags4;

        int w0 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeP0(x0), SubVoxelQuadLayout.encodeP0(y0));
        int w1 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeP0(z0), SubVoxelQuadLayout.encodeEdge(e1x));
        int w2 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeEdge(e1y), SubVoxelQuadLayout.encodeEdge(e1z));
        int w3 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeEdge(e2x), SubVoxelQuadLayout.encodeEdge(e2y));
        int w4 = SubVoxelQuadLayout.packHalfPair(SubVoxelQuadLayout.encodeEdge(e2z), materialId);
        int w5 = (SubVoxelQuadLayout.encodeUv10(u0) & 0x3FF)
            | ((SubVoxelQuadLayout.encodeUv10(v0) & 0x3FF) << 10)
            | ((SubVoxelQuadLayout.encodeUv10(u1) & 0x3FF) << 20)
            | ((tintType & 0x3) << 30);
        int w6 = (SubVoxelQuadLayout.encodeUv10(v1) & 0x3FF)
            | ((SubVoxelQuadLayout.encodeUv10(u3) & 0x3FF) << 10)
            | ((SubVoxelQuadLayout.encodeUv10(v3) & 0x3FF) << 20)
            | (hasQuadLight ? SubVoxelQuadLayout.W6_FLAG_HAS_QUAD_LIGHT : 0);
        int w7 = (chunkSectionId & 0xFFFFF) | ((flags12 & 0xFFF) << 20);

        sink.acceptSubVoxel(w0, w1, w2, w3, w4, w5, w6, w7, minX, minY, minZ, maxX, maxY, maxZ, cutout);
        return KIND_SUB_VOXEL;
    }

    private static int tryEmitPackedAxis(
        float x0, float y0, float z0, float u0, float v0,
        float x1, float y1, float z1, float u1, float v1,
        float x2, float y2, float z2, float u2, float v2,
        float x3, float y3, float z3, float u3, float v3,
        float nx, float ny, float nz,
        float minX, float minY, float minZ,
        float maxX, float maxY, float maxZ,
        int materialId,
        int chunkSectionId,
        int tintType,
        boolean cutout,
        boolean leaf,
        int skyLight,
        int blockLight,
        boolean hasQuadLight,
        QuadSink sink
    ) {
        int faceDir;
        int bx;
        int by;
        int bz;
        int w;
        int h;

        if (maxY - minY <= POS_EPS) {
            if (Math.abs(nx) > POS_EPS || Math.abs(nz) > POS_EPS || Math.abs(ny) <= POS_EPS) {
                return KIND_SKIPPED;
            }
            int py = Math.round(minY);
            if (Math.abs(minY - py) > POS_EPS) {
                return KIND_SKIPPED;
            }
            if (ny < 0.0f) {
                faceDir = FACE_NEG_Y;
                by = py;
            } else {
                faceDir = FACE_POS_Y;
                by = py - 1;
            }
            bx = Math.round(minX);
            bz = Math.round(minZ);
            w = Math.round(maxX - minX);
            h = Math.round(maxZ - minZ);
            if (!isIntNear(minX, bx) || !isIntNear(minZ, bz)
                || !isIntNear(maxX, bx + w) || !isIntNear(maxZ, bz + h)) {
                return KIND_SKIPPED;
            }
        } else if (maxZ - minZ <= POS_EPS) {
            if (Math.abs(nx) > POS_EPS || Math.abs(ny) > POS_EPS || Math.abs(nz) <= POS_EPS) {
                return KIND_SKIPPED;
            }
            int pz = Math.round(minZ);
            if (Math.abs(minZ - pz) > POS_EPS) {
                return KIND_SKIPPED;
            }
            if (nz < 0.0f) {
                faceDir = FACE_NEG_Z;
                bz = pz;
            } else {
                faceDir = FACE_POS_Z;
                bz = pz - 1;
            }
            bx = Math.round(minX);
            by = Math.round(minY);
            w = Math.round(maxX - minX);
            h = Math.round(maxY - minY);
            if (!isIntNear(minX, bx) || !isIntNear(minY, by)
                || !isIntNear(maxX, bx + w) || !isIntNear(maxY, by + h)) {
                return KIND_SKIPPED;
            }
        } else if (maxX - minX <= POS_EPS) {
            if (Math.abs(ny) > POS_EPS || Math.abs(nz) > POS_EPS || Math.abs(nx) <= POS_EPS) {
                return KIND_SKIPPED;
            }
            int px = Math.round(minX);
            if (Math.abs(minX - px) > POS_EPS) {
                return KIND_SKIPPED;
            }
            if (nx < 0.0f) {
                faceDir = FACE_NEG_X;
                bx = px;
            } else {
                faceDir = FACE_POS_X;
                bx = px - 1;
            }
            bz = Math.round(minZ);
            by = Math.round(minY);
            w = Math.round(maxZ - minZ);
            h = Math.round(maxY - minY);
            if (!isIntNear(minZ, bz) || !isIntNear(minY, by)
                || !isIntNear(maxZ, bz + w) || !isIntNear(maxY, by + h)) {
                return KIND_SKIPPED;
            }
        } else {
            return KIND_SKIPPED;
        }

        if (bx < 0 || bx > 15 || by < 0 || by > 15 || bz < 0 || bz > 15
            || w < 1 || w > 16 || h < 1 || h > 16) {
            return KIND_SKIPPED;
        }

        // Verify all 4 corners and their UVs match decodeAxisQuadBasis/decodeAxisQuadCorner in common_structs.glsl
        float ox = bx;
        float oy = by;
        float oz = bz;
        float ux = 0.0f;
        float uy = 0.0f;
        float uz = 0.0f;
        float vx = 0.0f;
        float vy = 0.0f;
        float vz = 0.0f;
        switch (faceDir) {
            case FACE_NEG_Y -> {
                ux = 1.0f;
                vz = 1.0f;
            }
            case FACE_POS_Y -> {
                oy += 1.0f;
                oz += h;
                ux = 1.0f;
                vz = -1.0f;
            }
            case FACE_NEG_Z -> {
                ox += w;
                ux = -1.0f;
                vy = 1.0f;
            }
            case FACE_POS_Z -> {
                oz += 1.0f;
                ux = 1.0f;
                vy = 1.0f;
            }
            case FACE_NEG_X -> {
                uz = 1.0f;
                vy = 1.0f;
            }
            case FACE_POS_X -> {
                ox += 1.0f;
                oz += w;
                uz = -1.0f;
                vy = 1.0f;
            }
            default -> {
                return KIND_SKIPPED;
            }
        }

        int matchedOrient = -1;
        for (int orient = 0; orient < 8; orient++) {
            int matchedMask = 0;
            matchedMask |= matchAxisCorner(x0, y0, z0, u0, v0, ox, oy, oz, ux, uy, uz, vx, vy, vz, w, h, orient);
            matchedMask |= matchAxisCorner(x1, y1, z1, u1, v1, ox, oy, oz, ux, uy, uz, vx, vy, vz, w, h, orient);
            matchedMask |= matchAxisCorner(x2, y2, z2, u2, v2, ox, oy, oz, ux, uy, uz, vx, vy, vz, w, h, orient);
            matchedMask |= matchAxisCorner(x3, y3, z3, u3, v3, ox, oy, oz, ux, uy, uz, vx, vy, vz, w, h, orient);
            if (matchedMask == 0b1111) {
                matchedOrient = orient;
                break;
            }
        }
        if (matchedOrient < 0) {
            return KIND_SKIPPED;
        }

        int flags = PackedAxisQuadLayout.packFlags(cutout, matchedOrient, leaf, tintType);
        int subFlags = hasQuadLight ? PackedAxisQuadLayout.packQuadLightSubFlags(skyLight, blockLight) : 0;
        int posAndSize = PackedAxisQuadLayout.packPosAndSize(bx, by, bz, w, h, faceDir, false, flags);
        int materialAndUv = PackedAxisQuadLayout.packMaterialAndUv(materialId, 0);
        int sectionAndMeta = PackedAxisQuadLayout.packSectionAndMeta(chunkSectionId, subFlags);

        sink.acceptPackedAxis(
            posAndSize,
            materialAndUv,
            sectionAndMeta,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            faceDir,
            cutout
        );
        return KIND_PACKED_AXIS;
    }

    private static int matchAxisCorner(
        float x, float y, float z, float u, float v,
        float ox, float oy, float oz,
        float ux, float uy, float uz,
        float vx, float vy, float vz,
        int w, int h,
        int uvOrient
    ) {
        for (int c = 0; c < 4; c++) {
            float cx = c & 1;
            float cy = (c >>> 1) & 1;
            float px = ox + ux * (cx * w) + vx * (cy * h);
            float py = oy + uy * (cx * w) + vy * (cy * h);
            float pz = oz + uz * (cx * w) + vz * (cy * h);
            float tu = (uvOrient & PackedAxisQuadLayout.UV_ORIENT_SWAP_UV) != 0 ? cy : cx;
            float tv = (uvOrient & PackedAxisQuadLayout.UV_ORIENT_SWAP_UV) != 0 ? cx : cy;
            if ((uvOrient & PackedAxisQuadLayout.UV_ORIENT_FLIP_U) != 0) {
                tu = 1.0f - tu;
            }
            if ((uvOrient & PackedAxisQuadLayout.UV_ORIENT_FLIP_V) != 0) {
                tv = 1.0f - tv;
            }
            if (Math.abs(x - px) <= POS_EPS
                && Math.abs(y - py) <= POS_EPS
                && Math.abs(z - pz) <= POS_EPS
                && Math.abs(u - tu) <= UV_EPS
                && Math.abs(v - tv) <= UV_EPS) {
                return 1 << c;
            }
        }
        return 0;
    }

    private static boolean isIntNear(float value, int target) {
        return Math.abs(value - target) <= POS_EPS;
    }

    private static boolean inP0Range(float value) {
        return value >= MIN_P0 && value <= MAX_P0;
    }

    private static boolean inEdgeRange(float value) {
        return value >= -16.0f && value <= MAX_EDGE;
    }
}
