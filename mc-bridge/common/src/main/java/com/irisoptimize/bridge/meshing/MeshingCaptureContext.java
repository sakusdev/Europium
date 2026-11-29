package com.irisoptimize.bridge.meshing;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.coregl.buffer.WorkerStagingPool;
import com.irisoptimize.coregl.layout.ClusterMetaLayout;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.coregl.layout.SubVoxelQuadLayout;
import com.irisoptimize.pipeline.VBufferWord;
import com.irisoptimize.pipeline.mvp.MvpRenderPipeline;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.parameters.AlphaCutoffParameter;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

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

    private long subOpaqueBuf;
    private int subOpaqueCap;
    private int subOpaqueCount;

    private long subCutoutBuf;
    private int subCutoutCap;
    private int subCutoutCount;

    private long clusterScratchBuf;
    private int clusterScratchCap;
    private int clusterScratchCount;

    private final ClusterAccumulator axisOpaqueCluster = new ClusterAccumulator();
    private final ClusterAccumulator axisCutoutCluster = new ClusterAccumulator();
    private final ClusterAccumulator subOpaqueCluster = new ClusterAccumulator();
    private final ClusterAccumulator subCutoutCluster = new ClusterAccumulator();

    private int currentSecX;
    private int currentSecY;
    private int currentSecZ;
    private int sectionSkySum;
    private int sectionBlockSum;
    private int sectionQuadLightCount;
    private boolean active;
    private boolean closed;

    public MeshingCaptureContext(SpriteMaterialMapper materialMapper) {
        this(
            materialMapper,
            () -> IrisOptimizeWorldRenderer.getInstance().activeWorkerStaging(),
            IrisOptimizeWorldRenderer.getInstance()::getPreRegisteredSectionId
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
        if (!cutout && resolvedPass != DefaultTerrainRenderPasses.SOLID) {
            return;
        }

        float uMin;
        float vMin;
        float uSpan;
        float vSpan;
        if (sprite != null) {
            uMin = sprite.getU0();
            vMin = sprite.getV0();
            uSpan = sprite.getU1() - uMin;
            vSpan = sprite.getV1() - vMin;
        } else {
            uMin = 0.0f;
            vMin = 0.0f;
            uSpan = 1.0f;
            vSpan = 1.0f;
        }

        float safeUSpan = Math.abs(uSpan) > 1e-7f ? uSpan : 1.0f;
        float safeVSpan = Math.abs(vSpan) > 1e-7f ? vSpan : 1.0f;

        float alphaCutoff = resolveAlphaCutoff(material, cutout);
        int tintPacked = SpriteMaterialMapper.abgrToArgbTint(vertices[0].color);
        int materialId = materialMapper.getOrRegister(uMin, vMin, safeUSpan, safeVSpan, alphaCutoff, tintPacked);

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
        SectionQuadClassifier.classifyAndEmit(
            vtx0.x, vtx0.y, vtx0.z, nu0, nv0,
            vtx1.x, vtx1.y, vtx1.z, nu1, nv1,
            vtx2.x, vtx2.y, vtx2.z, nu2, nv2,
            vtx3.x, vtx3.y, vtx3.z, nu3, nv3,
            materialId,
            0, // Patched with render-thread 20-bit chunkSectionID on upload
            0,
            cutout,
            false,
            emissive,
            noShade,
            avgSky,
            avgBlock,
            true,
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
        if (cutout) {
            int idx = axisCutoutCount++;
            ensureAxisCutoutCapacity(axisCutoutCount);
            long addr = axisCutoutBuf + (long) idx * PackedAxisQuadLayout.SIZE_BYTES;
            PackedAxisQuadLayout.write(addr, posAndSize, materialAndUv, sectionAndMeta);
            appendQuadToCluster(axisCutoutCluster, LAYER_1A_AXIS, idx, true, minX, minY, minZ, maxX, maxY, maxZ);
        } else {
            int idx = axisOpaqueCount++;
            ensureAxisOpaqueCapacity(axisOpaqueCount);
            long addr = axisOpaqueBuf + (long) idx * PackedAxisQuadLayout.SIZE_BYTES;
            PackedAxisQuadLayout.write(addr, posAndSize, materialAndUv, sectionAndMeta);
            appendQuadToCluster(axisOpaqueCluster, LAYER_1A_AXIS, idx, false, minX, minY, minZ, maxX, maxY, maxZ);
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

        flushCluster(axisOpaqueCluster, LAYER_1A_AXIS, false);
        flushCluster(axisCutoutCluster, LAYER_1A_AXIS, true);
        flushCluster(subOpaqueCluster, LAYER_1B_SUBVOXEL, false);
        flushCluster(subCutoutCluster, LAYER_1B_SUBVOXEL, true);

        int aoCount = axisOpaqueCount;
        int acCount = axisCutoutCount;
        int soCount = subOpaqueCount;
        int scCount = subCutoutCount;
        int clCount = clusterScratchCount;

        int secX = currentSecX;
        int secY = currentSecY;
        int secZ = currentSecZ;
        int secLightEntry = computeSectionLightEntry();

        if (aoCount == 0 && acCount == 0 && soCount == 0 && scCount == 0) {
            resetCursors();
            return new SectionMeshPayload(secX, secY, secZ, 0L, 0, 0L, 0, 0L, 0, 0L, 0, 0L, 0, secLightEntry);
        }

        WorkerStagingPool pool = workerStagingSupplier != null ? workerStagingSupplier.get() : null;
        int preRegSecId = (pool != null && !pool.isClosed() && sectionIdLookup != null)
            ? sectionIdLookup.getSectionId(secX, secY, secZ)
            : 0;

        long aoPtr = stageOrCopyBucket(
            pool, preRegSecId, axisOpaqueBuf, aoCount,
            PackedAxisQuadLayout.SIZE_BYTES, PackedAxisQuadLayout.ALIGNMENT, LAYER_1A_AXIS, true
        );
        SectionMeshPayload.StagedSlice aoStaged = lastStagedSlice;

        long acPtr = stageOrCopyBucket(
            pool, preRegSecId, axisCutoutBuf, acCount,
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

        resetCursors();

        return new SectionMeshPayload(
            secX, secY, secZ,
            aoPtr, aoCount, aoStaged,
            acPtr, acCount, acStaged,
            soPtr, soCount, soStaged,
            scPtr, scCount, scStaged,
            clPtr, outClCount,
            secLightEntry
        );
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
                    return 0L;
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
        subOpaqueCount = 0;
        subCutoutCount = 0;
        clusterScratchCount = 0;
        sectionSkySum = 0;
        sectionBlockSum = 0;
        sectionQuadLightCount = 0;
        axisOpaqueCluster.reset();
        axisCutoutCluster.reset();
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
        int layerAndFlags = ClusterMetaLayout.packLayerAndFlags(layerId, 0, acc.count, cutout ? 1 : 0);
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
        axisOpaqueCap = 0;
        axisCutoutCap = 0;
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
}
