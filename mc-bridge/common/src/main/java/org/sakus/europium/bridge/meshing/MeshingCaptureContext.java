package org.sakus.europium.bridge.meshing;

import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import org.sakus.europium.coregl.buffer.WorkerStagingPool;
import org.sakus.europium.coregl.layout.ClusterMetaLayout;
import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.coregl.layout.SubVoxelQuadLayout;
import org.sakus.europium.coregl.layout.TranslucentQuadLayout;
import org.sakus.europium.coregl.layout.VoxelSectionMaskLayout;
import org.sakus.europium.pipeline.VBufferWord;
import org.sakus.europium.pipeline.mvp.MvpRenderPipeline;
import me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.material.Material;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.material.parameters.AlphaCutoffParameter;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import org.lwjgl.system.MemoryUtil;

import java.util.IdentityHashMap;
import java.util.function.Supplier;

/**
 * Per-{@code ChunkBuildContext} off-heap meshing capture accumulator (ZERO GL calls, ZERO WC reads).
 *
 * <p>Safe under {@code ChunkBuilder.tryStealTask} main-thread execution because every
 * {@code ChunkBuildContext} (worker or main-thread {@code localContext}) owns an independent instance.
 */
public final class MeshingCaptureContext implements AutoCloseable, SectionQuadClassifier.QuadSink {
    @FunctionalInterface
    public interface SectionIdLookup {
        int getSectionId(int secX, int secY, int secZ);
    }

    private static final int INITIAL_BUCKET_CAP = 512;
    private static final int INITIAL_CLUSTER_CAP = 32;
    private static final int TINY_BUCKET_THRESHOLD = 16;
    private static final int LAYER_1A_AXIS = MvpRenderPipeline.LAYER_1A_AXIS;
    private static final int LAYER_1B_SUBVOXEL = MvpRenderPipeline.LAYER_1B_SUBVOXEL;

    private final SpriteMaterialMapper materialMapper;
    private final Supplier<WorkerStagingPool> workerStagingSupplier;
    private final SectionIdLookup sectionIdLookup;
    private final WorkerStagingPool.Slice stagingSliceScratch = new WorkerStagingPool.Slice();
    private SectionMeshPayload.StagedSlice lastStagedSlice;

    private long axisOpaqueBuf;
    private int axisOpaqueCap;
    private int axisOpaqueCount;

    private long axisCutoutBuf;
    private int axisCutoutCap;
    private int axisCutoutCount;

    private long axisLeafCutoutBuf;
    private int axisLeafCutoutCap;
    private int axisLeafCutoutCount;

    private long greedyOpaqueBuf;
    private int greedyOpaqueCap;

    private long greedyCutoutBuf;
    private int greedyCutoutCap;

    private final GreedyAxisMesher greedyMesher = new GreedyAxisMesher();
    private final GreedyAxisMesher.MergeResult opaqueMergeResult = new GreedyAxisMesher.MergeResult();
    private final GreedyAxisMesher.MergeResult cutoutMergeResult = new GreedyAxisMesher.MergeResult();
    private final GreedyAxisMesher.MergeResult leafMergeResult = new GreedyAxisMesher.MergeResult();

    private long subOpaqueBuf;
    private int subOpaqueCap;
    private int subOpaqueCount;

    private long subCutoutBuf;
    private int subCutoutCap;
    private int subCutoutCount;

    private long translucentWaterBuf;
    private int translucentWaterCap;
    private int translucentWaterCount;
    private long translucentOitBuf;
    private int translucentOitCap;
    private int translucentOitCount;
    private long translucentAdditiveBuf;
    private int translucentAdditiveCap;
    private int translucentAdditiveCount;

    private long clusterScratchBuf;
    private int clusterScratchCap;
    private int clusterScratchCount;

    private final ClusterAccumulator subOpaqueCluster = new ClusterAccumulator();
    private final ClusterAccumulator subCutoutCluster = new ClusterAccumulator();

    private int currentSecX;
    private int currentSecY;
    private int currentSecZ;
    private int sectionSkySum;
    private int sectionBlockSum;
    private int sectionQuadLightCount;
    private final byte[] voxelLightScratch = new byte[SectionInfoLayout.PAGE_VOXELS];
    private byte[] capturedVoxelLight4096;
    private int capturedUniformLightEntry = -1;
    private final long[] solidMaskBricks = new long[VoxelSectionMaskLayout.BRICK_COUNT];
    private final long[] approxMaskBricks = new long[VoxelSectionMaskLayout.BRICK_COUNT];
    private long capturedVoxelMaskPairPtr;
    private final IdentityHashMap<Object, CachedSpriteSlot> spriteCache = new IdentityHashMap<>(256);
    private CachedSpriteSlot nullSpriteSlot;
    private final Object[] ctmMru = new Object[8];
    private int ctmMruCursor;
    private long cachedMapperEpoch = -1L;
    private boolean active;
    private boolean closed;
    private boolean biome2dActive = true;
    private BlockState currentBlockState;
    private TextureAtlasSprite pendingSpriteHint;
    private boolean pendingNoShade;

    public MeshingCaptureContext(SpriteMaterialMapper materialMapper) {
        this(
            materialMapper,
            () -> EuropiumWorldRenderer.getInstance().activeWorkerStaging(),
            EuropiumWorldRenderer.getInstance()::getPreRegisteredSectionId
        );
    }

    public MeshingCaptureContext(
        SpriteMaterialMapper materialMapper,
        Supplier<WorkerStagingPool> workerStagingSupplier,
        SectionIdLookup sectionIdLookup
    ) {
        this.materialMapper = materialMapper;
        this.workerStagingSupplier = workerStagingSupplier;
        this.sectionIdLookup = sectionIdLookup;
    }

    public void beginSection(int secX, int secY, int secZ) {
        if (closed) {
            return;
        }
        resetCursors();
        this.currentSecX = secX;
        this.currentSecY = secY;
        this.currentSecZ = secZ;
        this.active = true;
    }

    public boolean isActive() {
        return active && !closed;
    }

    public void setCurrentBlockState(BlockState state) {
        this.currentBlockState = state;
    }

    public BlockState getCurrentBlockState() {
        return this.currentBlockState;
    }

    public void setPendingQuadHint(TextureAtlasSprite sprite, boolean noShade) {
        this.pendingSpriteHint = sprite;
        this.pendingNoShade = noShade;
    }

    public void clearPendingQuadHint() {
        this.pendingSpriteHint = null;
        this.pendingNoShade = false;
    }

    public TextureAtlasSprite getPendingSpriteHint() {
        return this.pendingSpriteHint;
    }

    public boolean isPendingNoShade() {
        return this.pendingNoShade;
    }

    /**
     * Captures 4096-byte voxel light ({@code (sky << 4) | block}) from Sodium's {@code ClonedChunkSection}
     * sky/block {@link DataLayer}s without allocating when the section light is uniform.
     */
    public void captureSectionLight(DataLayer skyLayer, DataLayer blockLayer) {
        if (!active || closed) {
            return;
        }
        int uniformEntry = extractVoxelLight4096(skyLayer, blockLayer, voxelLightScratch);
        if (uniformEntry >= 0) {
            this.capturedUniformLightEntry = uniformEntry;
            if (this.capturedVoxelLight4096 != null) {
                SectionMeshPayload.returnLightBuffer(this.capturedVoxelLight4096);
                this.capturedVoxelLight4096 = null;
            }
        } else {
            this.capturedUniformLightEntry = -1;
            byte[] dst = this.capturedVoxelLight4096;
            if (dst == null) {
                dst = SectionMeshPayload.borrowLightBuffer();
                this.capturedVoxelLight4096 = dst;
            }
            System.arraycopy(voxelLightScratch, 0, dst, 0, SectionInfoLayout.PAGE_VOXELS);
        }
    }

    boolean canCaptureVoxelMasks() {
        return active && !closed;
    }

    long[] solidMaskBrickScratch() {
        return solidMaskBricks;
    }

    long[] approxMaskBrickScratch() {
        return approxMaskBricks;
    }

    void finalizeCapturedVoxelMasks(boolean anyOccupied, long[] solidBricks, long[] approxBricks) {
        if (!active || closed) {
            return;
        }
        if (!anyOccupied) {
            if (this.capturedVoxelMaskPairPtr != 0L) {
                SectionMeshPayload.returnMaskPairPtr(this.capturedVoxelMaskPairPtr);
                this.capturedVoxelMaskPairPtr = 0L;
            }
            return;
        }
        long ptr = this.capturedVoxelMaskPairPtr;
        if (ptr == 0L) {
            ptr = SectionMeshPayload.borrowMaskPairPtr();
            this.capturedVoxelMaskPairPtr = ptr;
        }
        long solidSum = 0L;
        long approxSum = 0L;
        for (int b = 0; b < VoxelSectionMaskLayout.BRICK_COUNT; b++) {
            long sb = solidBricks[b];
            long ab = approxBricks[b] | sb;
            if (sb != 0L) {
                solidSum |= (1L << b);
            }
            if (ab != 0L) {
                approxSum |= (1L << b);
            }
            VoxelSectionMaskLayout.writeBrickMask(ptr, b, sb);
            VoxelSectionMaskLayout.writeBrickMask(ptr + 520L, b, ab);
        }
        VoxelSectionMaskLayout.writeSummaryMask(ptr, solidSum);
        VoxelSectionMaskLayout.writeSummaryMask(ptr + 520L, approxSum);
    }

    /**
     * Extracts 4096 voxel light bytes {@code (sky << 4) | block} into {@code out4096}.
     *
     * @return encoded uniform {@code lightEntry} if all 4096 voxels match, or {@code -1} if non-uniform.
     */
    public static int extractVoxelLight4096(DataLayer skyLayer, DataLayer blockLayer, byte[] out4096) {
        boolean skyHomog = skyLayer == null || skyLayer.isDefinitelyHomogenous();
        boolean blockHomog = blockLayer == null || blockLayer.isDefinitelyHomogenous();
        int skyUniform = skyLayer == null ? 0 : (skyHomog ? (skyLayer.get(0, 0, 0) & 0xF) : 0);
        int blockUniform = blockLayer == null ? 0 : (blockHomog ? (blockLayer.get(0, 0, 0) & 0xF) : 0);
        if (skyHomog && blockHomog) {
            return SectionInfoLayout.encodeUniformLightEntry(skyUniform, blockUniform);
        }

        byte[] skyBytes = skyHomog ? null : skyLayer.getData();
        byte[] blockBytes = blockHomog ? null : blockLayer.getData();
        if ((!skyHomog && (skyBytes == null || skyBytes.length < 2048))
            || (!blockHomog && (blockBytes == null || blockBytes.length < 2048))) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int s = skyHomog ? skyUniform : (skyLayer.get(x, y, z) & 0xF);
                        int b = blockHomog ? blockUniform : (blockLayer.get(x, y, z) & 0xF);
                        out4096[SectionInfoLayout.voxelIndex(x, y, z)] = SectionInfoLayout.packLightByte(s, b);
                    }
                }
            }
        } else {
            int uniformSkyByte = skyUniform | (skyUniform << 4);
            int uniformBlockByte = blockUniform | (blockUniform << 4);
            for (int i = 0; i < 2048; i++) {
                int sb = skyHomog ? uniformSkyByte : (skyBytes[i] & 0xFF);
                int bb = blockHomog ? uniformBlockByte : (blockBytes[i] & 0xFF);
                int base = i << 1;
                out4096[base] = (byte) (((sb & 0xF) << 4) | (bb & 0xF));
                out4096[base + 1] = (byte) ((((sb >>> 4) & 0xF) << 4) | ((bb >>> 4) & 0xF));
            }
        }

        byte first = out4096[0];
        for (int i = 1; i < SectionInfoLayout.PAGE_VOXELS; i++) {
            if (out4096[i] != first) {
                return -1;
            }
        }
        return SectionInfoLayout.encodeUniformLightEntry(
            SectionInfoLayout.decodeSkyFromByte(first),
            SectionInfoLayout.decodeBlockFromByte(first)
        );
    }

    public void setBiome2dActive(boolean biome2dActive) {
        this.biome2dActive = biome2dActive;
    }

    public boolean isBiome2dActive() {
        return biome2dActive;
    }

    public static int classifyTintType(BlockState state, int rawTintPacked) {
        if (rawTintPacked == SpriteMaterialMapper.DEFAULT_TINT_WHITE || state == null) {
            return PackedAxisQuadLayout.TINT_NONE;
        }
        if (state.is(Blocks.GRASS_BLOCK)
            || state.is(Blocks.GRASS)
            || state.is(Blocks.TALL_GRASS)
            || state.is(Blocks.FERN)
            || state.is(Blocks.LARGE_FERN)
            || state.is(Blocks.SUGAR_CANE)
            || state.is(Blocks.PINK_PETALS)) {
            return PackedAxisQuadLayout.TINT_GRASS;
        }
        if (state.getBlock() instanceof LeavesBlock || state.is(Blocks.VINE)) {
            return PackedAxisQuadLayout.TINT_FOLIAGE;
        }
        return PackedAxisQuadLayout.TINT_NONE;
    }

    /**
     * Captures a single quad emitted by Sodium's {@link BlockRenderer#bufferQuad} for {@code SOLID} or
     * {@code CUTOUT} passes into off-heap Layer 1a/1b scratch buffers.
     */
    public void captureBlockRendererQuad(
        ChunkVertexEncoder.Vertex[] vertices,
        TextureAtlasSprite sprite,
        Material material,
        TerrainRenderPass resolvedPass,
        BlockState state
    ) {
        captureBlockRendererQuad(vertices, sprite, material, resolvedPass, state, false);
    }

    public void captureBlockRendererQuad(
        ChunkVertexEncoder.Vertex[] vertices,
        TextureAtlasSprite sprite,
        Material material,
        TerrainRenderPass resolvedPass,
        BlockState state,
        boolean noShade
    ) {
        if (!active || closed || vertices == null || vertices.length < 4) {
            return;
        }
        boolean cutout = resolvedPass == DefaultTerrainRenderPasses.CUTOUT;
        boolean translucent = resolvedPass == DefaultTerrainRenderPasses.TRANSLUCENT;
        if (!cutout && resolvedPass != DefaultTerrainRenderPasses.SOLID
            && !(translucent && RendererFallbackHooks.shouldCaptureTranslucent())) {
            return;
        }

        CachedSpriteSlot slot = getOrCreateSpriteSlot(sprite);
        float midU = 0.25f * (vertices[0].u + vertices[1].u + vertices[2].u + vertices[3].u);
        float midV = 0.25f * (vertices[0].v + vertices[1].v + vertices[2].v + vertices[3].v);
        if (sprite == null
            || midU < slot.uMin - 1e-4f
            || midU > slot.uMin + slot.safeUSpan + 1e-4f
            || midV < slot.vMin - 1e-4f
            || midV > slot.vMin + slot.safeVSpan + 1e-4f) {
            TextureAtlasSprite resolved = findCtmSprite(midU, midV);
            if (resolved != null) {
                slot = getOrCreateSpriteSlot(resolved);
            }
        }
        float uMin = slot.uMin;
        float vMin = slot.vMin;
        float safeUSpan = slot.safeUSpan;
        float safeVSpan = slot.safeVSpan;

        float alphaCutoff = resolveAlphaCutoff(material, cutout);
        int rawTintPacked = SpriteMaterialMapper.abgrToArgbTint(vertices[0].color);
        int tintType = classifyTintType(state, rawTintPacked);
        int materialId = resolveCachedMaterial(slot, alphaCutoff, rawTintPacked, tintType);

        ChunkVertexEncoder.Vertex vtx0 = vertices[0];
        ChunkVertexEncoder.Vertex vtx1 = vertices[1];
        ChunkVertexEncoder.Vertex vtx2 = vertices[2];
        ChunkVertexEncoder.Vertex vtx3 = vertices[3];

        int sumSky = 0;
        int sumBlock = 0;
        for (int i = 0; i < 4; i++) {
            int light = vertices[i].light;
            sumSky += (light >>> 20) & 0xF;
            sumBlock += (light >>> 4) & 0xF;
        }
        int avgSky = Math.min(15, (sumSky + 2) >>> 2);
        int avgBlock = Math.min(15, (sumBlock + 2) >>> 2);
        sectionSkySum += avgSky;
        sectionBlockSum += avgBlock;
        sectionQuadLightCount++;

        float nu0 = (vtx0.u - uMin) / safeUSpan;
        float nv0 = (vtx0.v - vMin) / safeVSpan;
        float nu1 = (vtx1.u - uMin) / safeUSpan;
        float nv1 = (vtx1.v - vMin) / safeVSpan;
        float nu2 = (vtx2.u - uMin) / safeUSpan;
        float nv2 = (vtx2.v - vMin) / safeVSpan;
        float nu3 = (vtx3.u - uMin) / safeUSpan;
        float nv3 = (vtx3.v - vMin) / safeVSpan;

        boolean emissive = state != null && state.getLightEmission() > 0;
        boolean leaf = state != null && state.getBlock() instanceof LeavesBlock;
        if (cutout && !leaf) {
            float nuMin = Math.min(Math.min(nu0, nu1), Math.min(nu2, nu3));
            float nuMax = Math.max(Math.max(nu0, nu1), Math.max(nu2, nu3));
            float nvMin = Math.min(Math.min(nv0, nv1), Math.min(nv2, nv3));
            float nvMax = Math.max(Math.max(nv0, nv1), Math.max(nv2, nv3));
            if (slot.isUvRectFullyOpaque(nuMin, nvMin, nuMax, nvMax)) {
                cutout = false;
            }
        }
        if (translucent) {
            TranslucentCaptureHelper.captureTranslucent(
                this, vertices, state, materialId, nu0, nv0, nu1, nv1, nu2, nv2, emissive
            );
            return;
        }
        SectionQuadClassifier.classifyAndEmit(
            vtx0.x, vtx0.y, vtx0.z, nu0, nv0,
            vtx1.x, vtx1.y, vtx1.z, nu1, nv1,
            vtx2.x, vtx2.y, vtx2.z, nu2, nv2,
            vtx3.x, vtx3.y, vtx3.z, nu3, nv3,
            materialId,
            0, // Patched with render-thread 20-bit chunkSectionID on upload
            tintType,
            cutout,
            false,
            emissive,
            noShade,
            avgSky,
            avgBlock,
            true,
            leaf,
            this
        );
    }

    @Override
    public void acceptPackedAxis(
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
    ) {
        boolean leaf = (posAndSize & (PackedAxisQuadLayout.FLAG_LEAF << 24)) != 0;
        if (!cutout) {
            int idx = axisOpaqueCount++;
            ensureAxisOpaqueCapacity(axisOpaqueCount);
            long addr = axisOpaqueBuf + (long) idx * PackedAxisQuadLayout.SIZE_BYTES;
            PackedAxisQuadLayout.write(addr, posAndSize, materialAndUv, sectionAndMeta);
        } else if (!leaf) {
            int idx = axisCutoutCount++;
            ensureAxisCutoutCapacity(axisCutoutCount);
            long addr = axisCutoutBuf + (long) idx * PackedAxisQuadLayout.SIZE_BYTES;
            PackedAxisQuadLayout.write(addr, posAndSize, materialAndUv, sectionAndMeta);
        } else {
            int idx = axisLeafCutoutCount++;
            ensureAxisLeafCutoutCapacity(axisLeafCutoutCount);
            long addr = axisLeafCutoutBuf + (long) idx * PackedAxisQuadLayout.SIZE_BYTES;
            PackedAxisQuadLayout.write(addr, posAndSize, materialAndUv, sectionAndMeta);
        }
    }

    @Override
    public void acceptSubVoxel(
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
    ) {
        if (cutout) {
            int idx = subCutoutCount++;
            ensureSubCutoutCapacity(subCutoutCount);
            long addr = subCutoutBuf + (long) idx * SubVoxelQuadLayout.SIZE_BYTES;
            SubVoxelQuadLayout.writeWords(addr, w0, w1, w2, w3, w4, w5, w6, w7);
            appendQuadToCluster(subCutoutCluster, LAYER_1B_SUBVOXEL, idx, true, minX, minY, minZ, maxX, maxY, maxZ);
        } else {
            int idx = subOpaqueCount++;
            ensureSubOpaqueCapacity(subOpaqueCount);
            long addr = subOpaqueBuf + (long) idx * SubVoxelQuadLayout.SIZE_BYTES;
            SubVoxelQuadLayout.writeWords(addr, w0, w1, w2, w3, w4, w5, w6, w7);
            appendQuadToCluster(subOpaqueCluster, LAYER_1B_SUBVOXEL, idx, false, minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    /**
     * Finalizes the current section into an exact-sized {@link SectionMeshPayload} and resets
     * scratch cursors so the scratch buffers can be reused on the next task without reallocation.
     */
    public SectionMeshPayload buildPayloadAndReset() {
        if (!active || closed) {
            resetCursors();
            return null;
        }
        active = false;

        int rawAxisCount = axisOpaqueCount + axisCutoutCount + axisLeafCutoutCount;
        int soCount = subOpaqueCount;
        int scCount = subCutoutCount;

        int secX = currentSecX;
        int secY = currentSecY;
        int secZ = currentSecZ;
        int secLightEntry = capturedUniformLightEntry >= 0 ? capturedUniformLightEntry : computeSectionLightEntry();
        byte[] voxelLight = capturedVoxelLight4096;
        capturedVoxelLight4096 = null;

        if (rawAxisCount == 0 && soCount == 0 && scCount == 0) {
            resetCursors();
            return new SectionMeshPayload(
                secX, secY, secZ,
                0L, 0, null,
                0L, 0, null,
                0L, 0, null,
                0L, 0, null,
                0L, 0,
                secLightEntry,
                voxelLight,
                0, 0, 0,
                null, null
            );
        }

        int aoCount = 0;
        if (axisOpaqueCount > 0) {
            ensureGreedyOpaqueCapacity(axisOpaqueCount);
            aoCount = greedyMesher.mergeAndBucket(axisOpaqueBuf, axisOpaqueCount, greedyOpaqueBuf, opaqueMergeResult);
        } else {
            opaqueMergeResult.reset(0);
        }

        int rawCutoutTotal = axisCutoutCount + axisLeafCutoutCount;
        int acNonLeafCount = 0;
        int acLeafCount = 0;
        if (rawCutoutTotal > 0) {
            ensureGreedyCutoutCapacity(rawCutoutTotal);
            if (axisCutoutCount > 0) {
                acNonLeafCount = greedyMesher.mergeAndBucket(axisCutoutBuf, axisCutoutCount, greedyCutoutBuf, cutoutMergeResult);
            } else {
                cutoutMergeResult.reset(0);
            }
            if (axisLeafCutoutCount > 0) {
                long leafDst = greedyCutoutBuf + (long) acNonLeafCount * PackedAxisQuadLayout.SIZE_BYTES;
                acLeafCount = greedyMesher.mergeAndBucket(axisLeafCutoutBuf, axisLeafCutoutCount, leafDst, leafMergeResult);
            } else {
                leafMergeResult.reset(0);
            }
        } else {
            cutoutMergeResult.reset(0);
            leafMergeResult.reset(0);
        }
        int acCount = acNonLeafCount + acLeafCount;

        int[] bucketCounts = null;
        float[] bucketBounds = null;
        if (aoCount + acCount > 0) {
            bucketCounts = new int[SectionMeshPayload.TOTAL_AXIS_DIR_BUCKETS];
            bucketBounds = new float[SectionMeshPayload.TOTAL_AXIS_DIR_BUCKETS * 6];
            if (aoCount > 0) {
                compactAndCopyDirBuckets(
                    greedyOpaqueBuf,
                    axisOpaqueBuf,
                    opaqueMergeResult,
                    SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE,
                    bucketCounts,
                    bucketBounds
                );
            }
            if (acNonLeafCount > 0) {
                compactAndCopyDirBuckets(
                    greedyCutoutBuf,
                    axisCutoutBuf,
                    cutoutMergeResult,
                    SectionMeshPayload.AXIS_BUCKET_CUTOUT_BASE,
                    bucketCounts,
                    bucketBounds
                );
            }
            if (acLeafCount > 0) {
                long leafDst = greedyCutoutBuf + (long) acNonLeafCount * PackedAxisQuadLayout.SIZE_BYTES;
                compactAndCopyDirBuckets(
                    leafDst,
                    axisLeafCutoutBuf,
                    leafMergeResult,
                    SectionMeshPayload.AXIS_BUCKET_LEAF_CUTOUT_BASE,
                    bucketCounts,
                    bucketBounds
                );
            }

            emitMergedAxisClusters(0, SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE, bucketCounts, bucketBounds, false, false);
            emitMergedAxisClusters(0, SectionMeshPayload.AXIS_BUCKET_CUTOUT_BASE, bucketCounts, bucketBounds, true, false);
            emitMergedAxisClusters(acNonLeafCount, SectionMeshPayload.AXIS_BUCKET_LEAF_CUTOUT_BASE, bucketCounts, bucketBounds, true, true);
        }
        flushCluster(subOpaqueCluster, LAYER_1B_SUBVOXEL, false);
        flushCluster(subCutoutCluster, LAYER_1B_SUBVOXEL, true);

        int clCount = clusterScratchCount;

        WorkerStagingPool pool = workerStagingSupplier != null ? workerStagingSupplier.get() : null;
        int preRegSecId = (pool != null && !pool.isClosed() && sectionIdLookup != null)
            ? sectionIdLookup.getSectionId(secX, secY, secZ)
            : 0;

        long aoPtr = stageOrCopyBucket(
            pool, preRegSecId, greedyOpaqueBuf, aoCount,
            PackedAxisQuadLayout.SIZE_BYTES, PackedAxisQuadLayout.ALIGNMENT, LAYER_1A_AXIS, true
        );
        SectionMeshPayload.StagedSlice aoStaged = lastStagedSlice;

        long acPtr = stageOrCopyBucket(
            pool, preRegSecId, greedyCutoutBuf, acCount,
            PackedAxisQuadLayout.SIZE_BYTES, PackedAxisQuadLayout.ALIGNMENT, LAYER_1A_AXIS, true
        );
        SectionMeshPayload.StagedSlice acStaged = lastStagedSlice;

        long soPtr = stageOrCopyBucket(
            pool, preRegSecId, subOpaqueBuf, soCount,
            SubVoxelQuadLayout.SIZE_BYTES, SubVoxelQuadLayout.ALIGNMENT, LAYER_1B_SUBVOXEL, false
        );
        SectionMeshPayload.StagedSlice soStaged = lastStagedSlice;

        long scPtr = stageOrCopyBucket(
            pool, preRegSecId, subCutoutBuf, scCount,
            SubVoxelQuadLayout.SIZE_BYTES, SubVoxelQuadLayout.ALIGNMENT, LAYER_1B_SUBVOXEL, false
        );
        SectionMeshPayload.StagedSlice scStaged = lastStagedSlice;
        lastStagedSlice = null;

        boolean anyHostCopy = aoPtr != 0L || acPtr != 0L || soPtr != 0L || scPtr != 0L;
        long clPtr = anyHostCopy ? copyExact(clusterScratchBuf, (long) clCount * ClusterMetaLayout.SIZE_BYTES) : 0L;
        int outClCount = anyHostCopy ? clCount : 0;

        long maskPairPtr = this.capturedVoxelMaskPairPtr;
        this.capturedVoxelMaskPairPtr = 0L;
        long trWaterPtr = translucentWaterCount > 0 ? copyExact(translucentWaterBuf, (long) translucentWaterCount * TranslucentQuadLayout.SIZE_BYTES) : 0L;
        int trWaterCnt = trWaterPtr != 0L ? translucentWaterCount : 0;
        long trOitPtr = translucentOitCount > 0 ? copyExact(translucentOitBuf, (long) translucentOitCount * TranslucentQuadLayout.SIZE_BYTES) : 0L;
        int trOitCnt = trOitPtr != 0L ? translucentOitCount : 0;
        long trAddPtr = translucentAdditiveCount > 0 ? copyExact(translucentAdditiveBuf, (long) translucentAdditiveCount * TranslucentQuadLayout.SIZE_BYTES) : 0L;
        int trAddCnt = trAddPtr != 0L ? translucentAdditiveCount : 0;

        resetCursors();

        SectionMeshPayload payload = new SectionMeshPayload(
            secX, secY, secZ,
            aoPtr, aoCount, aoStaged,
            acPtr, acCount, acStaged,
            soPtr, soCount, soStaged,
            scPtr, scCount, scStaged,
            clPtr, outClCount,
            secLightEntry,
            voxelLight,
            rawAxisCount,
            aoCount + acCount,
            acLeafCount,
            bucketCounts,
            bucketBounds
        );
        if (maskPairPtr != 0L) {
            payload.attachVoxelMaskPairPtr(maskPairPtr);
        }
        if (trWaterCnt > 0 || trOitCnt > 0 || trAddCnt > 0) {
            payload.attachTranslucentBuckets(trWaterPtr, trWaterCnt, trOitPtr, trOitCnt, trAddPtr, trAddCnt);
        }
        return payload;
    }

    void appendTranslucentQuad(
        int bucket,
        float p0x, float p0y, float p0z,
        float e1x, float e1y, float e1z,
        float e2x, float e2y, float e2z,
        int materialId,
        float h00, float h10, float h01, float h11,
        float flowX, float flowY,
        float u0, float v0, float du, float dv,
        int flags
    ) {
        long addr;
        if (bucket == 0) {
            int idx = translucentWaterCount++;
            if (translucentWaterCount > translucentWaterCap) {
                translucentWaterCap = Math.max(translucentWaterCount, Math.max(64, translucentWaterCap * 2));
                translucentWaterBuf = MemoryUtil.nmemRealloc(translucentWaterBuf, (long) translucentWaterCap * TranslucentQuadLayout.SIZE_BYTES);
            }
            addr = translucentWaterBuf + (long) idx * TranslucentQuadLayout.SIZE_BYTES;
        } else if (bucket == 2) {
            int idx = translucentAdditiveCount++;
            if (translucentAdditiveCount > translucentAdditiveCap) {
                translucentAdditiveCap = Math.max(translucentAdditiveCount, Math.max(64, translucentAdditiveCap * 2));
                translucentAdditiveBuf = MemoryUtil.nmemRealloc(translucentAdditiveBuf, (long) translucentAdditiveCap * TranslucentQuadLayout.SIZE_BYTES);
            }
            addr = translucentAdditiveBuf + (long) idx * TranslucentQuadLayout.SIZE_BYTES;
        } else {
            int idx = translucentOitCount++;
            if (translucentOitCount > translucentOitCap) {
                translucentOitCap = Math.max(translucentOitCount, Math.max(64, translucentOitCap * 2));
                translucentOitBuf = MemoryUtil.nmemRealloc(translucentOitBuf, (long) translucentOitCap * TranslucentQuadLayout.SIZE_BYTES);
            }
            addr = translucentOitBuf + (long) idx * TranslucentQuadLayout.SIZE_BYTES;
        }
        TranslucentQuadLayout.write(
            addr, p0x, p0y, p0z, e1x, e1y, e1z, e2x, e2y, e2z,
            materialId, h00, h10, h01, h11, flowX, flowY, u0, v0, du, dv, 0, flags
        );
    }

    /**
     * Copies directional bucket counts & bounds, and if 2 or more buckets in the category have fewer
     * than {@value #TINY_BUCKET_THRESHOLD} quads, compacts those tiny buckets into a single trailing
     * non-directional bucket ({@code baseBucket + AXIS_BUCKET_TINY_OFFSET}) while leaving {@code >= 16}
     * directional buckets and solo tiny buckets untouched.
     */
    private static void compactAndCopyDirBuckets(
        long dstBuf,
        long scratchBuf,
        GreedyAxisMesher.MergeResult src,
        int baseBucket,
        int[] dstCounts,
        float[] dstBounds
    ) {
        int tinyBucketCount = 0;
        for (int dir = 0; dir < GreedyAxisMesher.FACE_DIR_COUNT; dir++) {
            int count = src.dirCounts[dir];
            if (count > 0 && count < TINY_BUCKET_THRESHOLD) {
                tinyBucketCount++;
            }
        }
        int tinyBucketSlot = baseBucket + SectionMeshPayload.AXIS_BUCKET_TINY_OFFSET;
        if (tinyBucketCount < 2) {
            for (int dir = 0; dir < GreedyAxisMesher.FACE_DIR_COUNT; dir++) {
                int count = src.dirCounts[dir];
                int bIdx = baseBucket + dir;
                dstCounts[bIdx] = count;
                if (count > 0) {
                    int fBase = bIdx * 6;
                    dstBounds[fBase] = src.dirMinX[dir];
                    dstBounds[fBase + 1] = src.dirMinY[dir];
                    dstBounds[fBase + 2] = src.dirMinZ[dir];
                    dstBounds[fBase + 3] = src.dirMaxX[dir];
                    dstBounds[fBase + 4] = src.dirMaxY[dir];
                    dstBounds[fBase + 5] = src.dirMaxZ[dir];
                }
            }
            dstCounts[tinyBucketSlot] = 0;
            return;
        }

        int dirTotal = src.totalOutputCount - src.extraBypassCount;
        int writeIdx = 0;

        for (int dir = 0; dir < GreedyAxisMesher.FACE_DIR_COUNT; dir++) {
            int count = src.dirCounts[dir];
            int bIdx = baseBucket + dir;
            if (count >= TINY_BUCKET_THRESHOLD) {
                long srcAddr = dstBuf + (long) src.dirOffsets[dir] * PackedAxisQuadLayout.SIZE_BYTES;
                long dstAddr = scratchBuf + (long) writeIdx * PackedAxisQuadLayout.SIZE_BYTES;
                MemoryUtil.memCopy(srcAddr, dstAddr, (long) count * PackedAxisQuadLayout.SIZE_BYTES);
                src.dirOffsets[dir] = writeIdx;
                dstCounts[bIdx] = count;
                int fBase = bIdx * 6;
                dstBounds[fBase] = src.dirMinX[dir];
                dstBounds[fBase + 1] = src.dirMinY[dir];
                dstBounds[fBase + 2] = src.dirMinZ[dir];
                dstBounds[fBase + 3] = src.dirMaxX[dir];
                dstBounds[fBase + 4] = src.dirMaxY[dir];
                dstBounds[fBase + 5] = src.dirMaxZ[dir];
                writeIdx += count;
            } else {
                dstCounts[bIdx] = 0;
            }
        }

        int tinyTotal = 0;
        float tinyMinX = Float.POSITIVE_INFINITY;
        float tinyMinY = Float.POSITIVE_INFINITY;
        float tinyMinZ = Float.POSITIVE_INFINITY;
        float tinyMaxX = Float.NEGATIVE_INFINITY;
        float tinyMaxY = Float.NEGATIVE_INFINITY;
        float tinyMaxZ = Float.NEGATIVE_INFINITY;

        for (int dir = 0; dir < GreedyAxisMesher.FACE_DIR_COUNT; dir++) {
            int count = src.dirCounts[dir];
            if (count > 0 && count < TINY_BUCKET_THRESHOLD) {
                long srcAddr = dstBuf + (long) src.dirOffsets[dir] * PackedAxisQuadLayout.SIZE_BYTES;
                long dstAddr = scratchBuf + (long) writeIdx * PackedAxisQuadLayout.SIZE_BYTES;
                MemoryUtil.memCopy(srcAddr, dstAddr, (long) count * PackedAxisQuadLayout.SIZE_BYTES);
                tinyMinX = Math.min(tinyMinX, src.dirMinX[dir]);
                tinyMinY = Math.min(tinyMinY, src.dirMinY[dir]);
                tinyMinZ = Math.min(tinyMinZ, src.dirMinZ[dir]);
                tinyMaxX = Math.max(tinyMaxX, src.dirMaxX[dir]);
                tinyMaxY = Math.max(tinyMaxY, src.dirMaxY[dir]);
                tinyMaxZ = Math.max(tinyMaxZ, src.dirMaxZ[dir]);
                writeIdx += count;
                tinyTotal += count;
                src.dirCounts[dir] = 0;
                src.dirOffsets[dir] = writeIdx;
            }
        }

        if (dirTotal > 0) {
            MemoryUtil.memCopy(scratchBuf, dstBuf, (long) dirTotal * PackedAxisQuadLayout.SIZE_BYTES);
        }

        dstCounts[tinyBucketSlot] = tinyTotal;
        int fBase = tinyBucketSlot * 6;
        dstBounds[fBase] = tinyMinX;
        dstBounds[fBase + 1] = tinyMinY;
        dstBounds[fBase + 2] = tinyMinZ;
        dstBounds[fBase + 3] = tinyMaxX;
        dstBounds[fBase + 4] = tinyMaxY;
        dstBounds[fBase + 5] = tinyMaxZ;
    }

    private void emitMergedAxisClusters(
        int baseOffsetInBuffer,
        int baseBucket,
        int[] bucketCounts,
        float[] bucketBounds,
        boolean cutout,
        boolean leafCutout
    ) {
        int cursor = baseOffsetInBuffer;
        for (int slot = 0; slot < SectionMeshPayload.AXIS_BUCKETS_PER_CATEGORY; slot++) {
            int bIdx = baseBucket + slot;
            int remaining = bucketCounts[bIdx];
            if (remaining <= 0) {
                continue;
            }
            boolean hasDir = slot < GreedyAxisMesher.FACE_DIR_COUNT;
            int faceDir = hasDir ? slot : 0;
            int baseFlags = ClusterMetaLayout.FLAG_ACTIVE
                | (hasDir ? ClusterMetaLayout.FLAG_HAS_FACE_DIR : 0)
                | (cutout ? ClusterMetaLayout.FLAG_CUTOUT : 0)
                | (leafCutout ? ClusterMetaLayout.FLAG_LEAF_CUTOUT : 0);
            int fBase = bIdx * 6;
            float minX = bucketBounds[fBase];
            float minY = bucketBounds[fBase + 1];
            float minZ = bucketBounds[fBase + 2];
            int extentPack = ClusterMetaLayout.packAabbExtent(
                bucketBounds[fBase + 3] - minX,
                bucketBounds[fBase + 4] - minY,
                bucketBounds[fBase + 5] - minZ
            );
            while (remaining > 0) {
                int slice = Math.min(remaining, VBufferWord.MAX_LOCAL_PRIMS);
                int idx = clusterScratchCount++;
                ensureClusterCapacity(clusterScratchCount);
                long addr = clusterScratchBuf + (long) idx * ClusterMetaLayout.SIZE_BYTES;
                int layerAndFlags = ClusterMetaLayout.packLayerAndFlags(LAYER_1A_AXIS, faceDir, slice, baseFlags);
                ClusterMetaLayout.write(addr, layerAndFlags, cursor, 0, 0, minX, minY, minZ, extentPack);
                cursor += slice;
                remaining -= slice;
            }
        }
    }

    private long stageOrCopyBucket(
        WorkerStagingPool pool,
        int preRegSecId,
        long srcBuf,
        int count,
        int strideBytes,
        int align,
        int layerKind,
        boolean isAxis
    ) {
        if (count <= 0 || srcBuf == 0L) {
            lastStagedSlice = null;
            return 0L;
        }
        long byteLength = (long) count * strideBytes;
        if (pool != null && !pool.isClosed() && preRegSecId > 0 && byteLength <= Integer.MAX_VALUE) {
            int maskedSecId = preRegSecId & 0xFFFFF;
            if (isAxis) {
                SectionMeshPayload.patchAxisSectionIds(srcBuf, count, maskedSecId);
            } else {
                SectionMeshPayload.patchSubVoxelSectionIds(srcBuf, count, maskedSecId);
            }
            if (pool.tryClaimSlice((int) byteLength, align, stagingSliceScratch)) {
                try {
                    MemoryUtil.memCopy(srcBuf, stagingSliceScratch.writePtr, byteLength);
                    pool.commitSlice(stagingSliceScratch, layerKind, 0L, maskedSecId);
                    lastStagedSlice = new SectionMeshPayload.StagedSlice(
                        stagingSliceScratch.slot,
                        stagingSliceScratch.bufferOffset,
                        stagingSliceScratch.byteLength,
                        stagingSliceScratch.epoch,
                        stagingSliceScratch.slotCycle,
                        maskedSecId
                    );
                    return copyExact(srcBuf, byteLength);
                } finally {
                    pool.finishWrite(stagingSliceScratch);
                }
            }
        }
        lastStagedSlice = null;
        return copyExact(srcBuf, byteLength);
    }

    private int computeSectionLightEntry() {
        if (sectionQuadLightCount <= 0) {
            return SectionInfoLayout.encodeUniformLightEntry(15, 0);
        }
        int half = sectionQuadLightCount >>> 1;
        int avgSky = Math.min(15, (sectionSkySum + half) / sectionQuadLightCount);
        int avgBlock = Math.min(15, (sectionBlockSum + half) / sectionQuadLightCount);
        return SectionInfoLayout.encodeUniformLightEntry(avgSky, avgBlock);
    }

    public void abortAndReset() {
        active = false;
        resetCursors();
    }

    /**
     * Releases native scratch buffers without permanently closing this context, so worker thread
     * exit or {@code ChunkBuilder.shutdown()} leaks zero native bytes while remaining safe if reused.
     */
    public void releaseNativeBuffers() {
        active = false;
        resetCursors();
        freeNativeScratchBuffers();
    }

    private void resetCursors() {
        axisOpaqueCount = 0;
        axisCutoutCount = 0;
        axisLeafCutoutCount = 0;
        subOpaqueCount = 0;
        subCutoutCount = 0;
        translucentWaterCount = 0;
        translucentOitCount = 0;
        translucentAdditiveCount = 0;
        clusterScratchCount = 0;
        sectionSkySum = 0;
        sectionBlockSum = 0;
        sectionQuadLightCount = 0;
        if (capturedVoxelLight4096 != null) {
            SectionMeshPayload.returnLightBuffer(capturedVoxelLight4096);
            capturedVoxelLight4096 = null;
        }
        if (capturedVoxelMaskPairPtr != 0L) {
            SectionMeshPayload.returnMaskPairPtr(capturedVoxelMaskPairPtr);
            capturedVoxelMaskPairPtr = 0L;
        }
        capturedUniformLightEntry = -1;
        currentBlockState = null;
        pendingSpriteHint = null;
        pendingNoShade = false;
        subOpaqueCluster.reset();
        subCutoutCluster.reset();
    }

    private void appendQuadToCluster(
        ClusterAccumulator acc,
        int layerId,
        int quadIndex,
        boolean cutout,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ
    ) {
        if (acc.count == VBufferWord.MAX_LOCAL_PRIMS) {
            flushCluster(acc, layerId, cutout);
        }
        acc.add(quadIndex, minX, minY, minZ, maxX, maxY, maxZ);
    }

    private void flushCluster(ClusterAccumulator acc, int layerId, boolean cutout) {
        if (acc.count <= 0) {
            return;
        }
        int idx = clusterScratchCount++;
        ensureClusterCapacity(clusterScratchCount);
        long addr = clusterScratchBuf + (long) idx * ClusterMetaLayout.SIZE_BYTES;
        int flags = ClusterMetaLayout.FLAG_ACTIVE | (cutout ? ClusterMetaLayout.FLAG_CUTOUT : 0);
        int layerAndFlags = ClusterMetaLayout.packLayerAndFlags(layerId, 0, acc.count, flags);
        int extentPack = ClusterMetaLayout.packAabbExtent(
            acc.maxX - acc.minX,
            acc.maxY - acc.minY,
            acc.maxZ - acc.minZ
        );
        ClusterMetaLayout.write(
            addr,
            layerAndFlags,
            acc.baseQuadIndex,
            0,
            0,
            acc.minX,
            acc.minY,
            acc.minZ,
            extentPack
        );
        acc.reset();
    }

    private static float resolveAlphaCutoff(Material material, boolean cutout) {
        if (!cutout) {
            return 0.0f;
        }
        if (material == null || material.alphaCutoff == null) {
            return 0.1f;
        }
        AlphaCutoffParameter param = material.alphaCutoff;
        if (param == AlphaCutoffParameter.HALF) {
            return 0.5f;
        }
        if (param == AlphaCutoffParameter.ONE) {
            return 1.0f;
        }
        return 0.1f;
    }

    private static long copyExact(long src, long byteLength) {
        if (src == 0L || byteLength <= 0L) {
            return 0L;
        }
        long dst = MemoryUtil.nmemAlloc(byteLength);
        if (dst == 0L) {
            throw new OutOfMemoryError("Failed to allocate " + byteLength + " bytes for SectionMeshPayload");
        }
        MemoryUtil.memCopy(src, dst, byteLength);
        return dst;
    }

    private void ensureAxisOpaqueCapacity(int required) {
        if (required <= axisOpaqueCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(axisOpaqueCap * 2, required));
        axisOpaqueBuf = realloc(axisOpaqueBuf, (long) newCap * PackedAxisQuadLayout.SIZE_BYTES);
        axisOpaqueCap = newCap;
    }

    private void ensureAxisCutoutCapacity(int required) {
        if (required <= axisCutoutCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(axisCutoutCap * 2, required));
        axisCutoutBuf = realloc(axisCutoutBuf, (long) newCap * PackedAxisQuadLayout.SIZE_BYTES);
        axisCutoutCap = newCap;
    }

    private void ensureAxisLeafCutoutCapacity(int required) {
        if (required <= axisLeafCutoutCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(axisLeafCutoutCap * 2, required));
        axisLeafCutoutBuf = realloc(axisLeafCutoutBuf, (long) newCap * PackedAxisQuadLayout.SIZE_BYTES);
        axisLeafCutoutCap = newCap;
    }

    private void ensureGreedyOpaqueCapacity(int required) {
        if (required <= greedyOpaqueCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(greedyOpaqueCap * 2, required));
        greedyOpaqueBuf = realloc(greedyOpaqueBuf, (long) newCap * PackedAxisQuadLayout.SIZE_BYTES);
        greedyOpaqueCap = newCap;
    }

    private void ensureGreedyCutoutCapacity(int required) {
        if (required <= greedyCutoutCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(greedyCutoutCap * 2, required));
        greedyCutoutBuf = realloc(greedyCutoutBuf, (long) newCap * PackedAxisQuadLayout.SIZE_BYTES);
        greedyCutoutCap = newCap;
    }

    private void ensureSubOpaqueCapacity(int required) {
        if (required <= subOpaqueCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(subOpaqueCap * 2, required));
        subOpaqueBuf = realloc(subOpaqueBuf, (long) newCap * SubVoxelQuadLayout.SIZE_BYTES);
        subOpaqueCap = newCap;
    }

    private void ensureSubCutoutCapacity(int required) {
        if (required <= subCutoutCap) {
            return;
        }
        int newCap = Math.max(INITIAL_BUCKET_CAP, Math.max(subCutoutCap * 2, required));
        subCutoutBuf = realloc(subCutoutBuf, (long) newCap * SubVoxelQuadLayout.SIZE_BYTES);
        subCutoutCap = newCap;
    }

    private void ensureClusterCapacity(int required) {
        if (required <= clusterScratchCap) {
            return;
        }
        int newCap = Math.max(INITIAL_CLUSTER_CAP, Math.max(clusterScratchCap * 2, required));
        clusterScratchBuf = realloc(clusterScratchBuf, (long) newCap * ClusterMetaLayout.SIZE_BYTES);
        clusterScratchCap = newCap;
    }

    private static long realloc(long existingPtr, long newBytes) {
        long ptr = existingPtr == 0L ? MemoryUtil.nmemAlloc(newBytes) : MemoryUtil.nmemRealloc(existingPtr, newBytes);
        if (ptr == 0L) {
            throw new OutOfMemoryError("Failed to allocate " + newBytes + " bytes in MeshingCaptureContext");
        }
        return ptr;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        active = false;
        resetCursors();
        freeNativeScratchBuffers();
    }

    private void freeNativeScratchBuffers() {
        if (axisOpaqueBuf != 0L) {
            MemoryUtil.nmemFree(axisOpaqueBuf);
            axisOpaqueBuf = 0L;
        }
        if (axisCutoutBuf != 0L) {
            MemoryUtil.nmemFree(axisCutoutBuf);
            axisCutoutBuf = 0L;
        }
        if (axisLeafCutoutBuf != 0L) {
            MemoryUtil.nmemFree(axisLeafCutoutBuf);
            axisLeafCutoutBuf = 0L;
        }
        if (greedyOpaqueBuf != 0L) {
            MemoryUtil.nmemFree(greedyOpaqueBuf);
            greedyOpaqueBuf = 0L;
        }
        if (greedyCutoutBuf != 0L) {
            MemoryUtil.nmemFree(greedyCutoutBuf);
            greedyCutoutBuf = 0L;
        }
        if (subOpaqueBuf != 0L) {
            MemoryUtil.nmemFree(subOpaqueBuf);
            subOpaqueBuf = 0L;
        }
        if (subCutoutBuf != 0L) {
            MemoryUtil.nmemFree(subCutoutBuf);
            subCutoutBuf = 0L;
        }
        if (clusterScratchBuf != 0L) {
            MemoryUtil.nmemFree(clusterScratchBuf);
            clusterScratchBuf = 0L;
        }
        if (translucentWaterBuf != 0L) {
            MemoryUtil.nmemFree(translucentWaterBuf);
            translucentWaterBuf = 0L;
        }
        if (translucentOitBuf != 0L) {
            MemoryUtil.nmemFree(translucentOitBuf);
            translucentOitBuf = 0L;
        }
        if (translucentAdditiveBuf != 0L) {
            MemoryUtil.nmemFree(translucentAdditiveBuf);
            translucentAdditiveBuf = 0L;
        }
        translucentWaterCap = 0;
        translucentOitCap = 0;
        translucentAdditiveCap = 0;
        axisOpaqueCap = 0;
        axisCutoutCap = 0;
        axisLeafCutoutCap = 0;
        greedyOpaqueCap = 0;
        greedyCutoutCap = 0;
        subOpaqueCap = 0;
        subCutoutCap = 0;
        clusterScratchCap = 0;
    }

    private static final class ClusterAccumulator {
        int baseQuadIndex;
        int count;
        float minX;
        float minY;
        float minZ;
        float maxX;
        float maxY;
        float maxZ;

        void reset() {
            baseQuadIndex = 0;
            count = 0;
        }

        void add(int quadIdx, float qMinX, float qMinY, float qMinZ, float qMaxX, float qMaxY, float qMaxZ) {
            if (count == 0) {
                baseQuadIndex = quadIdx;
                minX = qMinX;
                minY = qMinY;
                minZ = qMinZ;
                maxX = qMaxX;
                maxY = qMaxY;
                maxZ = qMaxZ;
            } else {
                minX = Math.min(minX, qMinX);
                minY = Math.min(minY, qMinY);
                minZ = Math.min(minZ, qMinZ);
                maxX = Math.max(maxX, qMaxX);
                maxY = Math.max(maxY, qMaxY);
                maxZ = Math.max(maxZ, qMaxZ);
            }
            count++;
        }
    }

    private void syncSpriteCacheEpoch() {
        long currentEpoch = materialMapper.epoch();
        if (cachedMapperEpoch != currentEpoch) {
            spriteCache.clear();
            nullSpriteSlot = null;
            for (int i = 0; i < ctmMru.length; i++) {
                ctmMru[i] = null;
            }
            ctmMruCursor = 0;
            cachedMapperEpoch = currentEpoch;
        }
    }

    private TextureAtlasSprite findCtmSprite(float midU, float midV) {
        for (int i = 0; i < ctmMru.length; i++) {
            TextureAtlasSprite sp = (TextureAtlasSprite) ctmMru[i];
            if (sp != null
                && midU >= sp.getU0() - 1e-5f
                && midU <= sp.getU1() + 1e-5f
                && midV >= sp.getV0() - 1e-5f
                && midV <= sp.getV1() + 1e-5f) {
                return sp;
            }
        }
        TextureAtlasSprite found = BlockAtlasSpriteLookup.findContaining(midU, midV);
        if (found != null) {
            ctmMru[ctmMruCursor] = found;
            ctmMruCursor = (ctmMruCursor + 1) & (ctmMru.length - 1);
        }
        return found;
    }

    private CachedSpriteSlot getOrCreateSpriteSlot(TextureAtlasSprite sprite) {
        syncSpriteCacheEpoch();
        if (sprite == null) {
            if (nullSpriteSlot == null) {
                nullSpriteSlot = new CachedSpriteSlot(null, 0.0f, 0.0f, 1.0f, 1.0f);
            }
            return nullSpriteSlot;
        }
        CachedSpriteSlot slot = spriteCache.get(sprite);
        if (slot == null) {
            float uMin = sprite.getU0();
            float vMin = sprite.getV0();
            float uSpan = sprite.getU1() - uMin;
            float vSpan = sprite.getV1() - vMin;
            float safeUSpan = Math.abs(uSpan) > 1e-7f ? uSpan : 1.0f;
            float safeVSpan = Math.abs(vSpan) > 1e-7f ? vSpan : 1.0f;
            String spriteName = (sprite.contents() != null && sprite.contents().name() != null)
                ? sprite.contents().name().toString()
                : null;
            SpriteOpacityHelper.OpacityInfo opacity = SpriteOpacityHelper.analyze(sprite);
            slot = new CachedSpriteSlot(
                spriteName,
                uMin,
                vMin,
                safeUSpan,
                safeVSpan,
                opacity.fullyOpaque(),
                opacity.width(),
                opacity.height(),
                opacity.transparentPrefixSum()
            );
            spriteCache.put(sprite, slot);
        }
        return slot;
    }

    CachedSpriteSlot getOrCreateSpriteSlotForTest(
        Object spriteIdentity,
        Supplier<String> spriteNameOnMiss,
        float uMin,
        float vMin,
        float uSpan,
        float vSpan
    ) {
        syncSpriteCacheEpoch();
        if (spriteIdentity == null) {
            if (nullSpriteSlot == null) {
                nullSpriteSlot = new CachedSpriteSlot(null, 0.0f, 0.0f, 1.0f, 1.0f);
            }
            return nullSpriteSlot;
        }
        CachedSpriteSlot slot = spriteCache.get(spriteIdentity);
        if (slot == null) {
            float safeUSpan = Math.abs(uSpan) > 1e-7f ? uSpan : 1.0f;
            float safeVSpan = Math.abs(vSpan) > 1e-7f ? vSpan : 1.0f;
            String name = spriteNameOnMiss != null ? spriteNameOnMiss.get() : null;
            slot = new CachedSpriteSlot(name, uMin, vMin, safeUSpan, safeVSpan);
            spriteCache.put(spriteIdentity, slot);
        }
        return slot;
    }

    int resolveCachedMaterial(CachedSpriteSlot slot, float alphaCutoff, int rawTintPacked, int tintType) {
        int alphaBits = Float.floatToRawIntBits(alphaCutoff == 0.0f ? 0.0f : alphaCutoff);
        int matId = slot.lookup(rawTintPacked, alphaBits, tintType, biome2dActive);
        if (matId >= 0) {
            return matId;
        }
        matId = materialMapper.getOrRegister(
            slot.spriteName,
            slot.uMin,
            slot.vMin,
            slot.safeUSpan,
            slot.safeVSpan,
            alphaCutoff,
            rawTintPacked,
            tintType,
            biome2dActive
        );
        slot.insert(rawTintPacked, alphaBits, tintType, biome2dActive, matId);
        return matId;
    }

    int spriteCacheSizeForTest() {
        return spriteCache.size();
    }

    static final class CachedSpriteSlot {
        private static final int INLINE_SLOTS = 4;

        final String spriteName;
        final float uMin;
        final float vMin;
        final float safeUSpan;
        final float safeVSpan;
        final boolean fullyOpaque;
        final int texWidth;
        final int texHeight;
        final int[] transparentPrefixSum;

        private final int[] rawTints = new int[INLINE_SLOTS];
        private final int[] alphaCutoffBits = new int[INLINE_SLOTS];
        private final byte[] tintTypes = new byte[INLINE_SLOTS];
        private final boolean[] biome2dFlags = new boolean[INLINE_SLOTS];
        private final int[] materialIds = new int[INLINE_SLOTS];
        private int count;

        CachedSpriteSlot(String spriteName, float uMin, float vMin, float safeUSpan, float safeVSpan) {
            this(spriteName, uMin, vMin, safeUSpan, safeVSpan, false, 0, 0, null);
        }

        CachedSpriteSlot(
            String spriteName,
            float uMin,
            float vMin,
            float safeUSpan,
            float safeVSpan,
            boolean fullyOpaque,
            int texWidth,
            int texHeight,
            int[] transparentPrefixSum
        ) {
            this.spriteName = spriteName;
            this.uMin = uMin;
            this.vMin = vMin;
            this.safeUSpan = safeUSpan;
            this.safeVSpan = safeVSpan;
            this.fullyOpaque = fullyOpaque;
            this.texWidth = texWidth;
            this.texHeight = texHeight;
            this.transparentPrefixSum = transparentPrefixSum;
        }

        boolean isUvRectFullyOpaque(float nuMin, float nvMin, float nuMax, float nvMax) {
            if (fullyOpaque) {
                return true;
            }
            if (transparentPrefixSum == null || texWidth <= 0 || texHeight <= 0) {
                return false;
            }
            float cu0 = Math.max(0.0f, Math.min(1.0f, nuMin));
            float cu1 = Math.max(0.0f, Math.min(1.0f, nuMax));
            float cv0 = Math.max(0.0f, Math.min(1.0f, nvMin));
            float cv1 = Math.max(0.0f, Math.min(1.0f, nvMax));
            int x0 = Math.max(0, (int) Math.floor(cu0 * texWidth) - 1);
            int x1 = Math.min(texWidth, (int) Math.ceil(cu1 * texWidth) + 1);
            int y0 = Math.max(0, (int) Math.floor(cv0 * texHeight) - 1);
            int y1 = Math.min(texHeight, (int) Math.ceil(cv1 * texHeight) + 1);
            if (x1 <= x0 || y1 <= y0) {
                return false;
            }
            int stride = texWidth + 1;
            int sum = transparentPrefixSum[y1 * stride + x1]
                - transparentPrefixSum[y0 * stride + x1]
                - transparentPrefixSum[y1 * stride + x0]
                + transparentPrefixSum[y0 * stride + x0];
            return sum == 0;
        }

        int lookup(int rawTintPacked, int alphaBits, int tintType, boolean biome2dActive) {
            for (int i = 0; i < count; i++) {
                if (rawTints[i] == rawTintPacked
                    && alphaCutoffBits[i] == alphaBits
                    && tintTypes[i] == (byte) tintType
                    && biome2dFlags[i] == biome2dActive) {
                    int matId = materialIds[i];
                    if (i > 0) {
                        for (int j = i; j > 0; j--) {
                            rawTints[j] = rawTints[j - 1];
                            alphaCutoffBits[j] = alphaCutoffBits[j - 1];
                            tintTypes[j] = tintTypes[j - 1];
                            biome2dFlags[j] = biome2dFlags[j - 1];
                            materialIds[j] = materialIds[j - 1];
                        }
                        rawTints[0] = rawTintPacked;
                        alphaCutoffBits[0] = alphaBits;
                        tintTypes[0] = (byte) tintType;
                        biome2dFlags[0] = biome2dActive;
                        materialIds[0] = matId;
                    }
                    return matId;
                }
            }
            return -1;
        }

        void insert(int rawTintPacked, int alphaBits, int tintType, boolean biome2dActive, int materialId) {
            int limit = Math.min(count, INLINE_SLOTS - 1);
            for (int j = limit; j > 0; j--) {
                rawTints[j] = rawTints[j - 1];
                alphaCutoffBits[j] = alphaCutoffBits[j - 1];
                tintTypes[j] = tintTypes[j - 1];
                biome2dFlags[j] = biome2dFlags[j - 1];
                materialIds[j] = materialIds[j - 1];
            }
            rawTints[0] = rawTintPacked;
            alphaCutoffBits[0] = alphaBits;
            tintTypes[0] = (byte) tintType;
            biome2dFlags[0] = biome2dActive;
            materialIds[0] = materialId;
            if (count < INLINE_SLOTS) {
                count++;
            }
        }
    }
}
