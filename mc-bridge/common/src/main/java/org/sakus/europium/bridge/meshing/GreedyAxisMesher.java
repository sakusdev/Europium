package org.sakus.europium.bridge.meshing;

import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;

import java.util.Arrays;

/**
 * Pure Java 21 64-bit SWAR slice-grid greedy mesher for Layer 1a {@code PackedAxisQuad}s (SPEC §5 + Phase 2B).
 *
 * <p>Operates over a {@code 16x16x16} section ({@code 6} face directions x {@code 16} slices x
 * {@code 16x16} {@code (u, v)} cells) with pre-allocated reusable primitive arrays so zero heap
 * allocations occur per section.
 *
 * <p>Only merges {@code 1x1} quads whose exact merge key
 * {@code (materialId, uvOffsetPack, quadLightSubFlags, flags8, rotHashFlag, chunkSectionId)} matches
 * within `[0..15]` section bounds. Any quad with {@code w > 1 || h > 1}, duplicate cell occupancy,
 * or out-of-range parameters bypasses cleanly into its directional bucket without corruption.
 */
public final class GreedyAxisMesher {
    public static final int FACE_DIR_COUNT = 6;
    private static final int SLICES_PER_DIR = 16;
    private static final int CELLS_PER_SLICE = 256;
    private static final int TOTAL_CELLS = FACE_DIR_COUNT * SLICES_PER_DIR * CELLS_PER_SLICE;
    private static final int INITIAL_BYPASS_CAP = 256;

    private static final boolean VECTOR_API_AVAILABLE = probeVectorApi();

    /**
     * Reusable per-call output summary containing per-direction offsets, counts, and tight AABBs.
     */
    public static final class MergeResult {
        public int rawInputCount;
        public int totalOutputCount;
        public int extraBypassCount;
        public final int[] dirOffsets = new int[FACE_DIR_COUNT];
        public final int[] dirCounts = new int[FACE_DIR_COUNT];
        public final float[] dirMinX = new float[FACE_DIR_COUNT];
        public final float[] dirMinY = new float[FACE_DIR_COUNT];
        public final float[] dirMinZ = new float[FACE_DIR_COUNT];
        public final float[] dirMaxX = new float[FACE_DIR_COUNT];
        public final float[] dirMaxY = new float[FACE_DIR_COUNT];
        public final float[] dirMaxZ = new float[FACE_DIR_COUNT];

        void reset(int rawCount) {
            this.rawInputCount = rawCount;
            this.totalOutputCount = 0;
            this.extraBypassCount = 0;
            Arrays.fill(dirOffsets, 0);
            Arrays.fill(dirCounts, 0);
            Arrays.fill(dirMinX, 0.0f);
            Arrays.fill(dirMinY, 0.0f);
            Arrays.fill(dirMinZ, 0.0f);
            Arrays.fill(dirMaxX, 0.0f);
            Arrays.fill(dirMaxY, 0.0f);
            Arrays.fill(dirMaxZ, 0.0f);
        }
    }

    // 4 longs (64 bits each = 256 bits) per (faceDir, slice) 16x16 grid
    private final long[] occMask = new long[FACE_DIR_COUNT * SLICES_PER_DIR * 4];
    private final long[] cellKeys = new long[TOTAL_CELLS];
    private final int[] cellSectionIds = new int[TOTAL_CELLS];
    private final long[] activeSliceBits = new long[2]; // 96 bits: (faceDir << 4) | slice

    private int[] bypassPosAndSize = new int[INITIAL_BYPASS_CAP];
    private int[] bypassMaterialAndUv = new int[INITIAL_BYPASS_CAP];
    private int[] bypassSectionAndMeta = new int[INITIAL_BYPASS_CAP];
    private int[] bypassFaceDirs = new int[INITIAL_BYPASS_CAP];
    private int bypassCount;

    private final MergeResult internalResult = new MergeResult();

    private static boolean probeVectorApi() {
        try {
            Class.forName("jdk.incubator.vector.VectorSpecies", false, GreedyAxisMesher.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Optional reflection-only probe indicating whether {@code jdk.incubator.vector.VectorSpecies}
     * is present at runtime (standard 64-bit SWAR path always runs without extra JVM flags).
     */
    public static boolean isVectorApiAvailable() {
        return VECTOR_API_AVAILABLE;
    }

    public int merge(long srcQuadsPtr, int srcCount, long dstQuadsPtr) {
        return mergeAndBucket(srcQuadsPtr, srcCount, dstQuadsPtr, internalResult);
    }

    /**
     * Greedy-merges {@code srcCount} {@link PackedAxisQuadLayout} entries from {@code srcQuadsPtr}
     * and writes the merged + bypassed quads grouped by {@code faceDir 0..5} into {@code dstQuadsPtr}.
     *
     * @return total number of output quads written to {@code dstQuadsPtr}.
     */
    public int mergeAndBucket(long srcQuadsPtr, int srcCount, long dstQuadsPtr, MergeResult outResult) {
        if (outResult == null) {
            throw new IllegalArgumentException("outResult must not be null");
        }
        outResult.reset(Math.max(0, srcCount));
        if (srcCount <= 0 || srcQuadsPtr == 0L || dstQuadsPtr == 0L) {
            return 0;
        }

        activeSliceBits[0] = 0L;
        activeSliceBits[1] = 0L;
        bypassCount = 0;

        for (int i = 0; i < srcCount; i++) {
            long addr = srcQuadsPtr + (long) i * PackedAxisQuadLayout.SIZE_BYTES;
            int posAndSize = PackedAxisQuadLayout.readPosAndSize(addr);
            int materialAndUv = PackedAxisQuadLayout.readMaterialAndUv(addr);
            int sectionAndMeta = PackedAxisQuadLayout.readSectionAndMeta(addr);

            int x = PackedAxisQuadLayout.unpackX(posAndSize);
            int y = PackedAxisQuadLayout.unpackY(posAndSize);
            int z = PackedAxisQuadLayout.unpackZ(posAndSize);
            int w = PackedAxisQuadLayout.unpackWidth(posAndSize);
            int h = PackedAxisQuadLayout.unpackHeight(posAndSize);
            int faceDir = PackedAxisQuadLayout.unpackFaceDir(posAndSize);

            if (faceDir < 0 || faceDir >= FACE_DIR_COUNT || w != 1 || h != 1) {
                addBypass(posAndSize, materialAndUv, sectionAndMeta, faceDir);
                continue;
            }

            int slice;
            int u;
            int v;
            if (faceDir <= 1) {
                slice = y;
                u = x;
                v = z;
            } else if (faceDir <= 3) {
                slice = z;
                u = x;
                v = y;
            } else {
                slice = x;
                u = z;
                v = y;
            }

            int occIdx = (faceDir << 6) | (slice << 2) | (v >>> 2);
            long cellBit = 1L << (((v & 3) << 4) | u);
            if ((occMask[occIdx] & cellBit) != 0L) {
                addBypass(posAndSize, materialAndUv, sectionAndMeta, faceDir);
                continue;
            }

            boolean rotHashFlag = PackedAxisQuadLayout.unpackRotHashFlag(posAndSize);
            int flags8 = PackedAxisQuadLayout.unpackFlags(posAndSize);
            int subFlags = PackedAxisQuadLayout.unpackSubFlags(sectionAndMeta);
            int chunkSectionId = PackedAxisQuadLayout.unpackChunkSectionId(sectionAndMeta);

            long key = ((long) materialAndUv & 0xFFFF_FFFFL)
                | (((long) subFlags & 0xFFFL) << 32)
                | (((long) flags8 & 0xFFL) << 44)
                | ((rotHashFlag ? 1L : 0L) << 52);

            int cellIdx = (faceDir << 12) | (slice << 8) | (v << 4) | u;
            cellKeys[cellIdx] = key;
            cellSectionIds[cellIdx] = chunkSectionId;
            occMask[occIdx] |= cellBit;

            int ds = (faceDir << 4) | slice;
            activeSliceBits[ds >>> 6] |= 1L << (ds & 63);
        }

        int outIdx = 0;
        for (int faceDir = 0; faceDir < FACE_DIR_COUNT; faceDir++) {
            outResult.dirOffsets[faceDir] = outIdx;
            float dMinX = Float.POSITIVE_INFINITY;
            float dMinY = Float.POSITIVE_INFINITY;
            float dMinZ = Float.POSITIVE_INFINITY;
            float dMaxX = Float.NEGATIVE_INFINITY;
            float dMaxY = Float.NEGATIVE_INFINITY;
            float dMaxZ = Float.NEGATIVE_INFINITY;

            int dsBase = faceDir << 4;
            int sliceMask = (int) ((activeSliceBits[dsBase >>> 6] >>> (dsBase & 63)) & 0xFFFFL);
            while (sliceMask != 0) {
                int slice = Integer.numberOfTrailingZeros(sliceMask);
                sliceMask &= sliceMask - 1;

                int sliceOccBase = (faceDir << 6) | (slice << 2);
                int sliceCellBase = (faceDir << 12) | (slice << 8);

                for (int wordIdx = 0; wordIdx < 4; wordIdx++) {
                    long w = occMask[sliceOccBase + wordIdx];
                    while (w != 0L) {
                        int bit = Long.numberOfTrailingZeros(w);
                        int v = (wordIdx << 2) | (bit >>> 4);
                        int u = bit & 15;

                        int rowBase = sliceCellBase | (v << 4);
                        long key = cellKeys[rowBase | u];
                        int secId = cellSectionIds[rowBase | u];

                        int rowBits = (int) ((occMask[sliceOccBase + (v >>> 2)] >>> ((v & 3) << 4)) & 0xFFFFL);
                        int maxOccW = Math.min(16 - u, Integer.numberOfTrailingZeros(~(rowBits >>> u)));
                        int runW = 1;
                        while (runW < maxOccW
                            && cellKeys[rowBase | (u + runW)] == key
                            && cellSectionIds[rowBase | (u + runW)] == secId) {
                            runW++;
                        }

                        int rowRunMask = ((1 << runW) - 1) << u;

                        int runH = 1;
                        for (int nv = v + 1; nv < 16; nv++) {
                            int nextRowBits = (int) ((occMask[sliceOccBase + (nv >>> 2)] >>> ((nv & 3) << 4)) & 0xFFFFL);
                            if ((nextRowBits & rowRunMask) != rowRunMask) {
                                break;
                            }
                            int nRowBase = sliceCellBase | (nv << 4);
                            boolean rowMatch = true;
                            for (int du = 0; du < runW; du++) {
                                int cIdx = nRowBase | (u + du);
                                if (cellKeys[cIdx] != key || cellSectionIds[cIdx] != secId) {
                                    rowMatch = false;
                                    break;
                                }
                            }
                            if (!rowMatch) {
                                break;
                            }
                            runH++;
                        }

                        for (int ry = v; ry < v + runH; ry++) {
                            int rWord = ry >>> 2;
                            long clearBits = ((long) rowRunMask) << ((ry & 3) << 4);
                            occMask[sliceOccBase + rWord] &= ~clearBits;
                            if (rWord == wordIdx) {
                                w &= ~clearBits;
                            }
                        }

                        int bx;
                        int by;
                        int bz;
                        if (faceDir <= 1) {
                            bx = u;
                            by = slice;
                            bz = v;
                        } else if (faceDir <= 3) {
                            bx = u;
                            by = v;
                            bz = slice;
                        } else {
                            bx = slice;
                            by = v;
                            bz = u;
                        }

                        int flags8 = (int) ((key >>> 44) & 0xFFL);
                        boolean rotHashFlag = ((key >>> 52) & 1L) != 0L;
                        int subFlags = (int) ((key >>> 32) & 0xFFFL);
                        int materialAndUv = (int) key;

                        int outPosAndSize = PackedAxisQuadLayout.packPosAndSize(
                            bx, by, bz, runW, runH, faceDir, rotHashFlag, flags8
                        );
                        int outSectionAndMeta = PackedAxisQuadLayout.packSectionAndMeta(secId, subFlags);
                        long dstAddr = dstQuadsPtr + (long) outIdx * PackedAxisQuadLayout.SIZE_BYTES;
                        PackedAxisQuadLayout.write(dstAddr, outPosAndSize, materialAndUv, outSectionAndMeta);
                        outIdx++;

                        float qMinX;
                        float qMinY;
                        float qMinZ;
                        float qMaxX;
                        float qMaxY;
                        float qMaxZ;
                        if (faceDir == 0 || faceDir == 1) {
                            qMinX = bx;
                            qMaxX = bx + runW;
                            qMinZ = bz;
                            qMaxZ = bz + runH;
                            qMinY = qMaxY = (faceDir == 0) ? by : (by + 1);
                        } else if (faceDir == 2 || faceDir == 3) {
                            qMinX = bx;
                            qMaxX = bx + runW;
                            qMinY = by;
                            qMaxY = by + runH;
                            qMinZ = qMaxZ = (faceDir == 2) ? bz : (bz + 1);
                        } else {
                            qMinZ = bz;
                            qMaxZ = bz + runW;
                            qMinY = by;
                            qMaxY = by + runH;
                            qMinX = qMaxX = (faceDir == 4) ? bx : (bx + 1);
                        }
                        if (qMinX < dMinX) dMinX = qMinX;
                        if (qMinY < dMinY) dMinY = qMinY;
                        if (qMinZ < dMinZ) dMinZ = qMinZ;
                        if (qMaxX > dMaxX) dMaxX = qMaxX;
                        if (qMaxY > dMaxY) dMaxY = qMaxY;
                        if (qMaxZ > dMaxZ) dMaxZ = qMaxZ;
                    }
                }
            }

            if (bypassCount > 0) {
                for (int b = 0; b < bypassCount; b++) {
                    if (bypassFaceDirs[b] != faceDir) {
                        continue;
                    }
                    int bPos = bypassPosAndSize[b];
                    long dstAddr = dstQuadsPtr + (long) outIdx * PackedAxisQuadLayout.SIZE_BYTES;
                    PackedAxisQuadLayout.write(dstAddr, bPos, bypassMaterialAndUv[b], bypassSectionAndMeta[b]);
                    outIdx++;

                    int bx = PackedAxisQuadLayout.unpackX(bPos);
                    int by = PackedAxisQuadLayout.unpackY(bPos);
                    int bz = PackedAxisQuadLayout.unpackZ(bPos);
                    int bw = PackedAxisQuadLayout.unpackWidth(bPos);
                    int bh = PackedAxisQuadLayout.unpackHeight(bPos);
                    float qMinX;
                    float qMinY;
                    float qMinZ;
                    float qMaxX;
                    float qMaxY;
                    float qMaxZ;
                    if (faceDir == 0 || faceDir == 1) {
                        qMinX = bx;
                        qMaxX = bx + bw;
                        qMinZ = bz;
                        qMaxZ = bz + bh;
                        qMinY = qMaxY = (faceDir == 0) ? by : (by + 1);
                    } else if (faceDir == 2 || faceDir == 3) {
                        qMinX = bx;
                        qMaxX = bx + bw;
                        qMinY = by;
                        qMaxY = by + bh;
                        qMinZ = qMaxZ = (faceDir == 2) ? bz : (bz + 1);
                    } else {
                        qMinZ = bz;
                        qMaxZ = bz + bw;
                        qMinY = by;
                        qMaxY = by + bh;
                        qMinX = qMaxX = (faceDir == 4) ? bx : (bx + 1);
                    }
                    if (qMinX < dMinX) dMinX = qMinX;
                    if (qMinY < dMinY) dMinY = qMinY;
                    if (qMinZ < dMinZ) dMinZ = qMinZ;
                    if (qMaxX > dMaxX) dMaxX = qMaxX;
                    if (qMaxY > dMaxY) dMaxY = qMaxY;
                    if (qMaxZ > dMaxZ) dMaxZ = qMaxZ;
                }
            }

            int dirCount = outIdx - outResult.dirOffsets[faceDir];
            outResult.dirCounts[faceDir] = dirCount;
            if (dirCount > 0) {
                outResult.dirMinX[faceDir] = dMinX;
                outResult.dirMinY[faceDir] = dMinY;
                outResult.dirMinZ[faceDir] = dMinZ;
                outResult.dirMaxX[faceDir] = dMaxX;
                outResult.dirMaxY[faceDir] = dMaxY;
                outResult.dirMaxZ[faceDir] = dMaxZ;
            }
        }

        if (bypassCount > 0) {
            for (int b = 0; b < bypassCount; b++) {
                int fd = bypassFaceDirs[b];
                if (fd < 0 || fd >= FACE_DIR_COUNT) {
                    long dstAddr = dstQuadsPtr + (long) outIdx * PackedAxisQuadLayout.SIZE_BYTES;
                    PackedAxisQuadLayout.write(dstAddr, bypassPosAndSize[b], bypassMaterialAndUv[b], bypassSectionAndMeta[b]);
                    outIdx++;
                    outResult.extraBypassCount++;
                }
            }
        }

        outResult.totalOutputCount = outIdx;
        return outIdx;
    }

    private void addBypass(int posAndSize, int materialAndUv, int sectionAndMeta, int faceDir) {
        if (bypassCount >= bypassPosAndSize.length) {
            int newCap = bypassPosAndSize.length << 1;
            bypassPosAndSize = Arrays.copyOf(bypassPosAndSize, newCap);
            bypassMaterialAndUv = Arrays.copyOf(bypassMaterialAndUv, newCap);
            bypassSectionAndMeta = Arrays.copyOf(bypassSectionAndMeta, newCap);
            bypassFaceDirs = Arrays.copyOf(bypassFaceDirs, newCap);
        }
        int idx = bypassCount++;
        bypassPosAndSize[idx] = posAndSize;
        bypassMaterialAndUv[idx] = materialAndUv;
        bypassSectionAndMeta[idx] = sectionAndMeta;
        bypassFaceDirs[idx] = faceDir;
    }
}
