package com.irisoptimize.bridge.render;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.IrisOptimizeConstants;
import com.irisoptimize.bridge.meshing.IrisOptSectionPayloadHolder;
import com.irisoptimize.bridge.meshing.SectionMeshPayload;
import com.irisoptimize.bridge.meshing.SpriteMaterialMapper;
import com.irisoptimize.coregl.buffer.WorkerStagingPool;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.coregl.state.GlPixelUnpackState;
import com.irisoptimize.pipeline.mvp.MvpRenderPipeline;
import com.irisoptimize.pipeline.section.CameraRelativeFrameState;
import com.irisoptimize.pipeline.section.SectionTableManager;
import com.irisoptimize.pipeline.texture.BiomeColorMapManager;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Render-thread coordinator bridging Sodium 0.6.13 lifecycle & draw hooks into {@link MvpRenderPipeline}.
 *
 * <p>Maintains zero per-frame heap allocations via pre-allocated {@code float[16]} matrix scratch
 * buffers and never constructs GL 4.6 pipeline resources while {@code FALLBACK_SODIUM} is active.
 */
public final class IrisOptimizeWorldRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConstants.MOD_NAME);
    private static final int DEFAULT_LIGHT_ENTRY = SectionInfoLayout.encodeUniformLightEntry(15, 0);
    private static final IrisOptimizeWorldRenderer INSTANCE = new IrisOptimizeWorldRenderer();

    private static final int BIOME_RING_CHUNKS = BiomeColorMapManager.DEFAULT_GRID_BLOCKS_XZ >>> 4;
    private static final int BIOME_RING_SLOTS = BIOME_RING_CHUNKS * BIOME_RING_CHUNKS;
    private static final int LIGHT_DIRTY_QUEUE_CAP = 8192;
    private static final int LIGHT_DIRTY_QUEUE_MASK = LIGHT_DIRTY_QUEUE_CAP - 1;
    private static final boolean MC_RUNTIME_AVAILABLE = probeMinecraftRuntime();

    private static boolean probeMinecraftRuntime() {
        try {
            Class.forName("net.minecraft.core.BlockPos", false, IrisOptimizeWorldRenderer.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private final SpriteMaterialMapper materialMapper = new SpriteMaterialMapper(SpriteMaterialMapper.DEFAULT_CAPACITY);
    private final ConcurrentHashMap<Long, Integer> preRegisteredSectionIds = new ConcurrentHashMap<>();
    private final Map<String, MinecraftTextureAndBiomeBridge.AllocatedSprite> uploadedSprites = new HashMap<>();

    // Pre-allocated render-thread matrix & biome scratch buffers (zero per-frame heap allocations)
    private final float[] currViewScratch = new float[16];
    private final float[] prevViewScratch = new float[16];
    private final float[] projScratch = new float[16];
    private final int[] biomeGrassScratch = new int[256];
    private final int[] biomeFoliageScratch = new int[256];
    private final boolean[] biomeRingValid = new boolean[BIOME_RING_SLOTS];
    private final long[] biomeRingKeys = new long[BIOME_RING_SLOTS];
    private final int[] spriteUploadScratchBytesBox = new int[2];
    private final GlPixelUnpackState.Snapshot spriteUnpackSnapshot = new GlPixelUnpackState.Snapshot();
    private long spriteUploadScratchPtr;
    private Object mcBridgeHelper;
    private final List<GarbageCollectorMXBean> gcBeans = ManagementFactory.getGarbageCollectorMXBeans();

    private final long[] lightDirtyRing = new long[LIGHT_DIRTY_QUEUE_CAP];
    private final long[] lightDrainScratch = new long[LIGHT_DIRTY_QUEUE_CAP];
    private final byte[] lightVoxelScratch = new byte[SectionInfoLayout.PAGE_VOXELS];
    private int lightDirtyHead;
    private int lightDirtyTail;
    private int lightDirtyCount;

    private MvpRenderPipeline pipeline;
    private volatile WorkerStagingPool activeWorkerStaging;
    private boolean pipelineInitAttempted;
    private int syncedMaterialCount;
    private boolean hasPrevFrame;
    private boolean loggedSkippedDegenerateFrame;
    private boolean terrainRenderedThisFrame;
    private RenderSectionManager cachedVisibilityManager;
    private MvpRenderPipeline.SectionVisibilityPredicate cachedVisibilityPredicate;
    private double prevCamX;
    private double prevCamY;
    private double prevCamZ;
    private int frameIndex;

    private long lastProfileLogNs;
    private int profileFrameCount;
    private long profileCpuSumNs;
    private long profileDmaBytesSum;
    private long profileRawAxisQuadsSum;
    private long profileGreedyAxisQuadsSum;

    private long prevFrameEndNs;
    private long prevTotalGcCount;
    private long prevTotalGcTimeMs;
    private long pendingSectionUploadNs;
    private int pendingUploadedSections;
    private int pendingBiomeCols;
    private int pendingUploadedSprites;
    private long pendingLightUpdateNs;
    private int pendingLightSections;
    private String cachedSpikeThresholdProp;
    private double cachedSpikeThresholdMs = IrisOptimizeBootstrap.DEFAULT_SPIKE_THRESHOLD_MS;

    IrisOptimizeWorldRenderer() {
    }

    public static IrisOptimizeWorldRenderer getInstance() {
        return INSTANCE;
    }

    public SpriteMaterialMapper materialMapper() {
        return materialMapper;
    }

    public WorkerStagingPool activeWorkerStaging() {
        return activeWorkerStaging;
    }

    public int getPreRegisteredSectionId(int secX, int secY, int secZ) {
        Integer id = preRegisteredSectionIds.get(packSectionKey(secX, secY, secZ));
        return id != null ? id : SectionTableManager.UNLOADED_SECTION_ID;
    }

    public static long packSectionKey(int secX, int secY, int secZ) {
        return (((long) (secX & 0x3FFFFF)) << 42)
            | (((long) (secZ & 0x3FFFFF)) << 20)
            | ((long) (secY & 0xFFFFF));
    }

    public static int unpackSectionX(long key) {
        return (int) (key >> 42);
    }

    public static int unpackSectionZ(long key) {
        return (int) ((key << 22) >> 42);
    }

    public static int unpackSectionY(long key) {
        return (int) ((key << 44) >> 44);
    }

    /**
     * Enqueues a light-dirty chunk section coordinate for zero-rebuild Sparse Light Pool DMA
     * update on the render thread (zero heap allocations).
     */
    public void queueLightDirtySection(int secX, int secY, int secZ) {
        long key = packSectionKey(secX, secY, secZ);
        synchronized (lightDirtyRing) {
            if (lightDirtyCount > 0 && lightDirtyRing[(lightDirtyTail - 1) & LIGHT_DIRTY_QUEUE_MASK] == key) {
                return;
            }
            if (lightDirtyCount == LIGHT_DIRTY_QUEUE_CAP) {
                lightDirtyHead = (lightDirtyHead + 1) & LIGHT_DIRTY_QUEUE_MASK;
                lightDirtyCount--;
            }
            lightDirtyRing[lightDirtyTail] = key;
            lightDirtyTail = (lightDirtyTail + 1) & LIGHT_DIRTY_QUEUE_MASK;
            lightDirtyCount++;
        }
    }

    private void clearLightDirtyQueue() {
        synchronized (lightDirtyRing) {
            lightDirtyHead = 0;
            lightDirtyTail = 0;
            lightDirtyCount = 0;
        }
    }

    int lightDirtyQueueSize() {
        synchronized (lightDirtyRing) {
            return lightDirtyCount;
        }
    }

    private void drainLightDirtySections(MvpRenderPipeline active, int camSecX, int camSecY, int camSecZ) {
        long t0 = System.nanoTime();
        try {
            int count;
            synchronized (lightDirtyRing) {
                count = lightDirtyCount;
                if (count == 0) {
                    return;
                }
                for (int i = 0; i < count; i++) {
                    lightDrainScratch[i] = lightDirtyRing[(lightDirtyHead + i) & LIGHT_DIRTY_QUEUE_MASK];
                }
                lightDirtyHead = 0;
                lightDirtyTail = 0;
                lightDirtyCount = 0;
            }
            if (!MC_RUNTIME_AVAILABLE) {
                return;
            }
            Arrays.sort(lightDrainScratch, 0, count);
            pendingLightSections += getOrCreateMcBridgeHelper().drainLightDirtySections(
                active, lightDrainScratch, count, lightVoxelScratch, camSecX, camSecY, camSecZ
            );
        } finally {
            pendingLightUpdateNs += System.nanoTime() - t0;
        }
    }

    public void installSectionEvictionHook(MvpRenderPipeline active) {
        SectionTableManager st = active.sectionTable();
        st.setEvictionListener(evictedId -> {
            preRegisteredSectionIds.remove(packSectionKey(
                st.sectionCoordX(evictedId),
                st.sectionCoordY(evictedId),
                st.sectionCoordZ(evictedId)
            ));
            active.removeSectionGeometry(evictedId);
        });
    }

    /**
     * Registers a chunk section on the render thread when Sodium adds it.
     */
    public void onSectionAdded(int secX, int secY, int secZ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        long t0 = System.nanoTime();
        try {
            MvpRenderPipeline active = ensurePipelineInitialized();
            if (active == null) {
                return;
            }
            int sectionId = active.sectionTable().getSectionId(secX, secY, secZ);
            if (sectionId == SectionTableManager.UNLOADED_SECTION_ID) {
                sectionId = active.sectionTable().loadSection(secX, secY, secZ, DEFAULT_LIGHT_ENTRY);
            }
            preRegisteredSectionIds.put(packSectionKey(secX, secY, secZ), sectionId);
        } finally {
            pendingSectionUploadNs += System.nanoTime() - t0;
        }
    }

    /**
     * Unloads a chunk section and deactivates its GPU clusters when Sodium removes it.
     */
    public void onSectionRemoved(int secX, int secY, int secZ) {
        long t0 = System.nanoTime();
        boolean trackTime = this.pipeline != null || RendererFallbackHooks.shouldInterceptMeshing();
        try {
            preRegisteredSectionIds.remove(packSectionKey(secX, secY, secZ));
            MvpRenderPipeline active = this.pipeline;
            if (active == null) {
                return;
            }
            int sectionId = active.sectionTable().getSectionId(secX, secY, secZ);
            if (sectionId != SectionTableManager.UNLOADED_SECTION_ID) {
                active.removeSectionGeometry(sectionId);
                active.sectionTable().unloadSectionById(sectionId);
            }
        } finally {
            if (trackTime) {
                pendingSectionUploadNs += System.nanoTime() - t0;
            }
        }
    }

    /**
     * Uploads filtered valid {@link SectionMeshPayload} instances from Sodium's
     * {@code processChunkBuildResults} on the render thread and deterministically frees them.
     */
    public void uploadSectionPayloads(List<BuilderTaskOutput> filteredResults) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()
            || filteredResults == null
            || filteredResults.isEmpty()) {
            return;
        }
        long t0 = System.nanoTime();
        try {
            MvpRenderPipeline active = ensurePipelineInitialized();
            if (active == null) {
                return;
            }

            for (int i = 0, n = filteredResults.size(); i < n; i++) {
                BuilderTaskOutput out = filteredResults.get(i);
                if (!(out instanceof ChunkBuildOutput buildOutput)) {
                    continue;
                }
                IrisOptSectionPayloadHolder holder = (IrisOptSectionPayloadHolder) (Object) buildOutput;
                SectionMeshPayload payload = holder.irisOpt$getPayload();
                int secX;
                int secY;
                int secZ;
                if (payload != null) {
                    secX = payload.secX();
                    secY = payload.secY();
                    secZ = payload.secZ();
                } else if (buildOutput.render != null) {
                    secX = buildOutput.render.getChunkX();
                    secY = buildOutput.render.getChunkY();
                    secZ = buildOutput.render.getChunkZ();
                } else {
                    continue;
                }
                try {
                    applySectionPayload(active, secX, secY, secZ, payload);
                    pendingUploadedSections++;
                } catch (RuntimeException ex) {
                    LOGGER.warn(
                        "Skipping section ({}, {}, {}) upload due to pipeline capacity/state error: {}",
                        secX,
                        secY,
                        secZ,
                        ex.getMessage()
                    );
                } finally {
                    holder.irisOpt$clearAndClosePayload();
                }
            }
        } finally {
            pendingSectionUploadNs += System.nanoTime() - t0;
        }
    }

    public void applySectionPayload(
        MvpRenderPipeline active,
        int secX,
        int secY,
        int secZ,
        SectionMeshPayload payload
    ) {
        if (payload == null || payload.isEmpty()) {
            int existingId = active.sectionTable().getSectionId(secX, secY, secZ);
            if (existingId != SectionTableManager.UNLOADED_SECTION_ID) {
                active.removeSectionGeometry(existingId);
                if (payload != null) {
                    applyPayloadLight(active, existingId, payload);
                }
            } else if (payload != null && payload.voxelLight4096() != null) {
                int sectionId = active.sectionTable().loadSection(secX, secY, secZ, payload.sectionLightEntry());
                preRegisteredSectionIds.put(packSectionKey(secX, secY, secZ), sectionId);
                applyPayloadLight(active, sectionId, payload);
            }
            return;
        }

        int sectionId = active.sectionTable().getSectionId(secX, secY, secZ);
        if (sectionId == SectionTableManager.UNLOADED_SECTION_ID) {
            sectionId = active.sectionTable().loadSection(secX, secY, secZ, payload.sectionLightEntry());
        }
        applyPayloadLight(active, sectionId, payload);
        preRegisteredSectionIds.put(packSectionKey(secX, secY, secZ), sectionId);

        active.removeSectionGeometry(sectionId);
        payload.patchSectionId(sectionId);
        extractChunkBiomeColorsIfNeeded(active, secX, secY, secZ);
        profileRawAxisQuadsSum += payload.rawAxisQuadCount();
        profileGreedyAxisQuadsSum += payload.greedyAxisQuadCount();

        if (payload.hasDirectionalAxisBuckets()) {
            uploadDirectionalAxisBuckets(
                active,
                sectionId,
                false,
                false,
                SectionMeshPayload.AXIS_BUCKET_OPAQUE_BASE,
                0,
                payload,
                payload.axisOpaqueStaged(),
                payload.axisOpaquePtr(),
                payload.axisOpaqueCount()
            );
            int nonLeafOffset = uploadDirectionalAxisBuckets(
                active,
                sectionId,
                true,
                false,
                SectionMeshPayload.AXIS_BUCKET_CUTOUT_BASE,
                0,
                payload,
                payload.axisCutoutStaged(),
                payload.axisCutoutPtr(),
                payload.axisCutoutCount()
            );
            uploadDirectionalAxisBuckets(
                active,
                sectionId,
                true,
                true,
                SectionMeshPayload.AXIS_BUCKET_LEAF_CUTOUT_BASE,
                nonLeafOffset,
                payload,
                payload.axisCutoutStaged(),
                payload.axisCutoutPtr(),
                payload.axisCutoutCount()
            );
        } else {
            uploadBucket(
                active,
                sectionId,
                MvpRenderPipeline.LAYER_1A_AXIS,
                false,
                payload.axisOpaqueStaged(),
                payload.axisOpaquePtr(),
                payload.axisOpaqueCount()
            );
            uploadBucket(
                active,
                sectionId,
                MvpRenderPipeline.LAYER_1A_AXIS,
                true,
                payload.axisCutoutStaged(),
                payload.axisCutoutPtr(),
                payload.axisCutoutCount()
            );
        }
        uploadBucket(
            active,
            sectionId,
            MvpRenderPipeline.LAYER_1B_SUBVOXEL,
            false,
            payload.subVoxelOpaqueStaged(),
            payload.subVoxelOpaquePtr(),
            payload.subVoxelOpaqueCount()
        );
        uploadBucket(
            active,
            sectionId,
            MvpRenderPipeline.LAYER_1B_SUBVOXEL,
            true,
            payload.subVoxelCutoutStaged(),
            payload.subVoxelCutoutPtr(),
            payload.subVoxelCutoutCount()
        );
    }

    private static void applyPayloadLight(MvpRenderPipeline active, int sectionId, SectionMeshPayload payload) {
        byte[] voxelLight = payload.voxelLight4096();
        if (voxelLight != null) {
            int camSecX = active.frameState().camBlockX() >> 4;
            int camSecY = active.frameState().camBlockY() >> 4;
            int camSecZ = active.frameState().camBlockZ() >> 4;
            active.updateSectionLight(sectionId, voxelLight, camSecX, camSecY, camSecZ);
        } else {
            int lightEntry = payload.sectionLightEntry();
            active.updateUniformSectionLight(
                sectionId,
                SectionInfoLayout.decodeSkyLight(lightEntry),
                SectionInfoLayout.decodeBlockLight(lightEntry)
            );
        }
    }

    private static int uploadDirectionalAxisBuckets(
        MvpRenderPipeline active,
        int sectionId,
        boolean cutout,
        boolean leafCutout,
        int bucketBase,
        int startQuadOffset,
        SectionMeshPayload payload,
        SectionMeshPayload.StagedSlice staged,
        long hostPtr,
        int totalBucketQuads
    ) {
        if (totalBucketQuads <= 0) {
            return startQuadOffset;
        }
        boolean useStaged = staged != null
            && staged.isValid()
            && staged.epoch() == active.stagingEpoch()
            && staged.sectionId() == sectionId
            && active.workerStagingPool().isSlotCycleValid(staged.slot(), staged.slotCycle());
        int cursor = startQuadOffset;
        for (int dir = 0; dir < 6; dir++) {
            int bIdx = bucketBase + dir;
            int count = payload.axisBucketCount(bIdx);
            if (count <= 0) {
                continue;
            }
            long byteOffset = (long) cursor * PackedAxisQuadLayout.SIZE_BYTES;
            float minX = payload.axisBucketMinX(bIdx);
            float minY = payload.axisBucketMinY(bIdx);
            float minZ = payload.axisBucketMinZ(bIdx);
            float maxX = payload.axisBucketMaxX(bIdx);
            float maxY = payload.axisBucketMaxY(bIdx);
            float maxZ = payload.axisBucketMaxZ(bIdx);
            if (useStaged) {
                active.uploadQuadsFromWorkerStaging(
                    sectionId,
                    MvpRenderPipeline.LAYER_1A_AXIS,
                    cutout,
                    dir,
                    leafCutout,
                    staged.slot(),
                    staged.bufferOffset() + byteOffset,
                    count,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ
                );
            } else if (hostPtr != 0L) {
                active.uploadAxisQuads(
                    sectionId,
                    hostPtr + byteOffset,
                    count,
                    cutout,
                    dir,
                    leafCutout,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ
                );
            }
            cursor += count;
        }
        return cursor;
    }

    private static void uploadBucket(
        MvpRenderPipeline active,
        int sectionId,
        int layerKind,
        boolean cutout,
        SectionMeshPayload.StagedSlice staged,
        long hostPtr,
        int quadCount
    ) {
        if (quadCount <= 0) {
            return;
        }
        if (staged != null
            && staged.isValid()
            && staged.epoch() == active.stagingEpoch()
            && staged.sectionId() == sectionId
            && active.workerStagingPool().isSlotCycleValid(staged.slot(), staged.slotCycle())) {
            active.uploadQuadsFromWorkerStaging(
                sectionId,
                layerKind,
                cutout,
                staged.slot(),
                staged.bufferOffset(),
                quadCount
            );
            return;
        }
        if (hostPtr != 0L) {
            if (layerKind == MvpRenderPipeline.LAYER_1A_AXIS) {
                active.uploadAxisQuads(sectionId, hostPtr, quadCount, cutout);
            } else {
                active.uploadSubVoxelQuads(sectionId, hostPtr, quadCount, cutout);
            }
        }
    }

    /**
     * Extracts a JOML {@link Matrix4fc} into a column-major {@code float[16]} without heap allocation.
     */
    public static void extractColumnMajor(Matrix4fc m, float[] out16) {
        if (m == null) {
            throw new IllegalArgumentException("m must not be null");
        }
        if (out16 == null || out16.length < 16) {
            throw new IllegalArgumentException("out16 must have length >= 16");
        }
        out16[0] = m.m00();
        out16[1] = m.m01();
        out16[2] = m.m02();
        out16[3] = m.m03();
        out16[4] = m.m10();
        out16[5] = m.m11();
        out16[6] = m.m12();
        out16[7] = m.m13();
        out16[8] = m.m20();
        out16[9] = m.m21();
        out16[10] = m.m22();
        out16[11] = m.m23();
        out16[12] = m.m30();
        out16[13] = m.m31();
        out16[14] = m.m32();
        out16[15] = m.m33();
    }

    public void beginTerrainFrame() {
        terrainRenderedThisFrame = false;
    }

    public boolean isTerrainRenderedThisFrame() {
        return terrainRenderedThisFrame;
    }

    boolean tryClaimTerrainRenderThisFrame() {
        if (terrainRenderedThisFrame) {
            return false;
        }
        terrainRenderedThisFrame = true;
        return true;
    }

    /**
     * Render-thread terrain entry point invoked from {@code SodiumWorldRenderer.drawChunkLayer}
     * on {@code RenderType.solid()} with zero per-frame heap allocations.
     */
    public void renderTerrainFrameFromSodium(
        ChunkRenderMatrices matrices,
        double camX,
        double camY,
        double camZ
    ) {
        renderTerrainFrameFromSodium(null, matrices, camX, camY, camZ);
    }

    public void renderTerrainFrameFromSodium(
        RenderSectionManager renderSectionManager,
        ChunkRenderMatrices matrices,
        double camX,
        double camY,
        double camZ
    ) {
        if (terrainRenderedThisFrame || !RendererFallbackHooks.shouldExecuteMvpRender() || matrices == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainTarget = mc.getMainRenderTarget();
        if (mainTarget == null || mainTarget.viewWidth <= 0 || mainTarget.viewHeight <= 0) {
            return;
        }
        AbstractTexture blockAtlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        int blockAtlasTexId = blockAtlas != null ? blockAtlas.getId() : 0;
        if (blockAtlasTexId <= 0) {
            return;
        }

        extractColumnMajor(matrices.modelView(), currViewScratch);
        extractColumnMajor(matrices.projection(), projScratch);

        ClientLevel level = mc.level;
        float partialTick = mc.getTimer().getGameTimeDeltaPartialTick(true);
        int currTick = level != null ? (int) level.getGameTime() : 0;
        float sunAngle = level != null ? level.getSunAngle(partialTick) : 0.35f;
        float sunDirX = (float) -Math.sin(sunAngle);
        float sunDirY = (float) Math.cos(sunAngle);
        float sunDirZ = 0.25f;
        float skyBrightness = level != null ? level.getSkyDarken(partialTick) : 1.0f;

        MvpRenderPipeline active = ensurePipelineInitialized();
        if (active == null) {
            return;
        }
        if (renderSectionManager != null) {
            if (cachedVisibilityManager != renderSectionManager) {
                cachedVisibilityManager = renderSectionManager;
                cachedVisibilityPredicate = renderSectionManager::isSectionVisible;
            }
            active.updateVisibleSections(cachedVisibilityPredicate);
        } else {
            active.updateVisibleSections(null);
        }

        renderTerrainFrame(
            mainTarget.frameBufferId,
            mainTarget.viewWidth,
            mainTarget.viewHeight,
            blockAtlasTexId,
            camX,
            camY,
            camZ,
            currViewScratch,
            projScratch,
            sunDirX,
            sunDirY,
            sunDirZ,
            skyBrightness,
            currTick,
            partialTick
        );
    }

    /**
     * Pure-primitive render frame dispatch usable on the render thread without allocating objects.
     */
    public void renderTerrainFrame(
        int vanillaFboId,
        int width,
        int height,
        int blockAtlasTexId,
        double camX,
        double camY,
        double camZ,
        float[] currView16,
        float[] vanillaProj16,
        float sunDirX,
        float sunDirY,
        float sunDirZ,
        float sunIntensity,
        int currTick,
        float partialTick
    ) {
        if (terrainRenderedThisFrame || !RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        if (width <= 0 || height <= 0 || blockAtlasTexId <= 0) {
            return;
        }
        MvpRenderPipeline active = ensurePipelineInitialized();
        if (active == null) {
            return;
        }

        if (!tryPrepareFrameState(
            active.frameState(),
            width,
            height,
            camX,
            camY,
            camZ,
            currView16,
            vanillaProj16,
            sunDirX,
            sunDirY,
            sunDirZ,
            sunIntensity,
            currTick,
            partialTick
        )) {
            return;
        }
        terrainRenderedThisFrame = true;

        long frameCpuStartNs = System.nanoTime();
        long preFrameSectionUploadNs = pendingSectionUploadNs;

        int prevSynced = syncedMaterialCount;
        int newSynced = materialMapper.syncToRegistry(active.materialRegistry(), prevSynced);
        if (newSynced > prevSynced && active.isTextureArraysEnabled()) {
            syncSpritesToTextureArrays(active, prevSynced, newSynced);
        }
        syncedMaterialCount = newSynced;

        drainLightDirtySections(
            active,
            active.frameState().camBlockX() >> 4,
            active.frameState().camBlockY() >> 4,
            active.frameState().camBlockZ() >> 4
        );
        active.renderFrame(vanillaFboId, width, height, blockAtlasTexId);

        commitFrameHistory(camX, camY, camZ, currView16);

        long frameEndNs = System.nanoTime();
        long ourCpuNs = preFrameSectionUploadNs + (frameEndNs - frameCpuStartNs);
        double ourCpuMs = ourCpuNs / 1_000_000.0;
        double frameWallMs = prevFrameEndNs != 0L ? (frameEndNs - prevFrameEndNs) / 1_000_000.0 : ourCpuMs;
        prevFrameEndNs = frameEndNs;

        long currGcCount = sumGcCount();
        long currGcTimeMs = sumGcTimeMs();
        long gcCountDelta = Math.max(0L, currGcCount - prevTotalGcCount);
        long gcTimeMsDelta = Math.max(0L, currGcTimeMs - prevTotalGcTimeMs);
        prevTotalGcCount = currGcCount;
        prevTotalGcTimeMs = currGcTimeMs;

        boolean spikeLogEnabled = IrisOptimizeBootstrap.isSpikeLogEnabled();
        boolean profileLogEnabled = IrisOptimizeBootstrap.isProfileLogEnabled();
        if (spikeLogEnabled) {
            double thresholdMs = resolveSpikeThresholdMsZeroAlloc();
            if (frameWallMs > thresholdMs || ourCpuMs > thresholdMs) {
                LOGGER.warn(
                    String.format(
                        "Spike: totalMs=%.2f ourCpuMs=%.2f sectionUploadMs=%.2f(secs=%d,biomeCols=%d,sprites=%d) lightUpdateMs=%.2f(secs=%d) defragOrResizeMs=%.2f(defrag=%d,resize=%d) fenceWaitMs=%.2f gpuDispatchMs=%.2f gcDelta=[+%d/%dms]",
                        frameWallMs,
                        ourCpuMs,
                        pendingSectionUploadNs / 1_000_000.0,
                        pendingUploadedSections,
                        pendingBiomeCols,
                        pendingUploadedSprites,
                        pendingLightUpdateNs / 1_000_000.0,
                        pendingLightSections,
                        active.lastDefragOrResizeNs() / 1_000_000.0,
                        active.lastIdleDefragMoves(),
                        active.lastFrameResizes(),
                        active.lastFenceWaitNs() / 1_000_000.0,
                        active.lastGpuDispatchNs() / 1_000_000.0,
                        gcCountDelta,
                        gcTimeMsDelta
                    )
                );
            }
        }

        pendingSectionUploadNs = 0L;
        pendingUploadedSections = 0;
        pendingBiomeCols = 0;
        pendingUploadedSprites = 0;
        pendingLightUpdateNs = 0L;
        pendingLightSections = 0;

        if (profileLogEnabled) {
            recordProfileSample(active, ourCpuNs);
        }
    }

    boolean tryPrepareFrameState(
        CameraRelativeFrameState frameState,
        int width,
        int height,
        double camX,
        double camY,
        double camZ,
        float[] currView16,
        float[] vanillaProj16,
        float sunDirX,
        float sunDirY,
        float sunDirZ,
        float sunIntensity,
        int currTick,
        float partialTick
    ) {
        float[] effectivePrevView = hasPrevFrame ? prevViewScratch : currView16;
        double effectivePrevCamX = hasPrevFrame ? prevCamX : camX;
        double effectivePrevCamY = hasPrevFrame ? prevCamY : camY;
        double effectivePrevCamZ = hasPrevFrame ? prevCamZ : camZ;

        if (!frameState.tryUpdateFromMatrices(
            camX,
            camY,
            camZ,
            effectivePrevCamX,
            effectivePrevCamY,
            effectivePrevCamZ,
            currView16,
            effectivePrevView,
            vanillaProj16
        )) {
            if (!loggedSkippedDegenerateFrame) {
                loggedSkippedDegenerateFrame = true;
                LOGGER.info(
                    "Skipping terrain frame with degenerate/pre-tick projection or view matrix (e.g. initial fov=0 before first client tick)"
                );
            }
            return false;
        }

        frameState.setLightingAndTiming(
            sunDirX,
            sunDirY,
            sunDirZ,
            sunIntensity,
            0.0f,
            0.0f,
            width,
            height,
            currTick,
            partialTick,
            1.0f,
            frameIndex
        );
        return true;
    }

    void commitFrameHistory(double camX, double camY, double camZ, float[] currView16) {
        System.arraycopy(currView16, 0, prevViewScratch, 0, 16);
        prevCamX = camX;
        prevCamY = camY;
        prevCamZ = camZ;
        hasPrevFrame = true;
        frameIndex++;
    }

    boolean hasPrevFrame() {
        return hasPrevFrame;
    }

    boolean loggedSkippedDegenerateFrame() {
        return loggedSkippedDegenerateFrame;
    }

    int frameIndex() {
        return frameIndex;
    }

    float[] prevViewScratch() {
        return prevViewScratch;
    }

    public void onLevelLoad() {
        resetFrameTracking();
        if (RendererFallbackHooks.shouldExecuteMvpRender()) {
            ensurePipelineInitialized();
        }
    }

    public void onLevelUnload() {
        destroyPipeline();
    }

    public void onSectionManagerDestroy() {
        destroyPipeline();
    }

    public void onRendererReload() {
        destroyPipeline();
        materialMapper.clear();
    }

    private MvpRenderPipeline ensurePipelineInitialized() {
        if (pipeline != null) {
            return pipeline;
        }
        if (pipelineInitAttempted || !RendererFallbackHooks.shouldExecuteMvpRender()) {
            return null;
        }
        pipelineInitAttempted = true;
        try {
            Minecraft mc = Minecraft.getInstance();
            RenderTarget mainTarget = mc.getMainRenderTarget();
            int width = mainTarget != null && mainTarget.viewWidth > 0 ? mainTarget.viewWidth : 1280;
            int height = mainTarget != null && mainTarget.viewHeight > 0 ? mainTarget.viewHeight : 720;

            MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                SectionTableManager.DEFAULT_MAX_SECTIONS,
                SpriteMaterialMapper.DEFAULT_CAPACITY,
                2_097_152,
                2_097_152,
                65_536,
                32L * 1024L * 1024L,
                null,
                false
            );
            this.pipeline = new MvpRenderPipeline(width, height, cfg);
            this.pipeline.setFastStateGuard(true);
            this.pipeline.setProfilingEnabled(IrisOptimizeBootstrap.isProfileLogEnabled());
            this.pipeline.setLeafSolidifyDistance(IrisOptimizeBootstrap.getLeafSolidifyDistance());
            this.pipeline.setStochasticAlphaEnabled(IrisOptimizeBootstrap.isStochasticAlphaEnabled());
            this.pipeline.setTextureArraysEnabled(IrisOptimizeBootstrap.isTextureArraysEnabled());
            this.pipeline.setBc7AllRes(IrisOptimizeBootstrap.isBc7AllResEnabled());
            this.pipeline.setResizeListener((bufferName, oldBytes, newBytes) ->
                LOGGER.info("Resized GPU buffer {} ({} -> {} bytes)", bufferName, oldBytes, newBytes)
            );
            installSectionEvictionHook(this.pipeline);
            this.syncedMaterialCount = materialMapper.syncToRegistry(this.pipeline.materialRegistry(), 0);
            if (this.syncedMaterialCount > 0 && this.pipeline.isTextureArraysEnabled()) {
                syncSpritesToTextureArrays(this.pipeline, 0, this.syncedMaterialCount);
            }
            this.activeWorkerStaging = this.pipeline.workerStagingPool();
            resetFrameTracking();
            LOGGER.info(
                "Initialized Phase 1 MVP V-Buffer pipeline ({}x{}, maxMaterials={})",
                width,
                height,
                cfg.maxMaterials()
            );
            return this.pipeline;
        } catch (Throwable t) {
            LOGGER.error("Failed to initialize MvpRenderPipeline; locking FALLBACK_SODIUM", t);
            IrisOptimizeBootstrap.forceFallbackSodium("MvpRenderPipeline initialization failed: " + t.getMessage());
            destroyPipeline();
            return null;
        }
    }

    void resetFrameTracking() {
        hasPrevFrame = false;
        loggedSkippedDegenerateFrame = false;
        terrainRenderedThisFrame = false;
        frameIndex = 0;
        lastProfileLogNs = 0L;
        profileFrameCount = 0;
        profileCpuSumNs = 0L;
        profileDmaBytesSum = 0L;
        profileRawAxisQuadsSum = 0L;
        profileGreedyAxisQuadsSum = 0L;
        prevFrameEndNs = 0L;
        prevTotalGcCount = sumGcCount();
        prevTotalGcTimeMs = sumGcTimeMs();
        pendingSectionUploadNs = 0L;
        pendingUploadedSections = 0;
        pendingBiomeCols = 0;
        pendingUploadedSprites = 0;
        pendingLightUpdateNs = 0L;
        pendingLightSections = 0;
        cachedSpikeThresholdProp = System.getProperty(IrisOptimizeBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        cachedSpikeThresholdMs = IrisOptimizeBootstrap.getSpikeThresholdMs();
    }

    private long sumGcCount() {
        long total = 0L;
        for (int i = 0, n = gcBeans.size(); i < n; i++) {
            long c = gcBeans.get(i).getCollectionCount();
            if (c > 0L) {
                total += c;
            }
        }
        return total;
    }

    private long sumGcTimeMs() {
        long total = 0L;
        for (int i = 0, n = gcBeans.size(); i < n; i++) {
            long t = gcBeans.get(i).getCollectionTime();
            if (t > 0L) {
                total += t;
            }
        }
        return total;
    }

    private double resolveSpikeThresholdMsZeroAlloc() {
        String prop = System.getProperty(IrisOptimizeBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        if (prop != cachedSpikeThresholdProp) {
            cachedSpikeThresholdProp = prop;
            cachedSpikeThresholdMs = IrisOptimizeBootstrap.getSpikeThresholdMs();
        }
        return cachedSpikeThresholdMs;
    }

    private void recordProfileSample(MvpRenderPipeline active, long cpuNs) {
        long now = System.nanoTime();
        if (lastProfileLogNs == 0L) {
            lastProfileLogNs = now;
        }
        profileFrameCount++;
        profileCpuSumNs += cpuNs;
        profileDmaBytesSum += active.lastFrameDmaBytes();

        long elapsedNs = now - lastProfileLogNs;
        if (elapsedNs >= 1_000_000_000L && profileFrameCount > 0) {
            double fps = profileFrameCount * (1_000_000_000.0 / elapsedNs);
            double avgCpuMs = (profileCpuSumNs / (double) profileFrameCount) / 1_000_000.0;
            double avgDmaKb = (profileDmaBytesSum / (double) profileFrameCount) / 1024.0;
            double greedyPct = profileRawAxisQuadsSum > 0L
                ? (100.0 * profileGreedyAxisQuadsSum) / profileRawAxisQuadsSum
                : 100.0;
            int promotedLeaves = active.lastPromotedLeafQuadCount();
            int totalLeaves = active.lastTotalLeafQuadCount();
            double leafSolidPct = totalLeaves > 0 ? (100.0 * promotedLeaves) / totalLeaves : 0.0;
            var prof = active.profiler();
            LOGGER.info(
                String.format(
                    "Profile: fps=%.1f cpu=%.2fms dma=%.1fKB/f visSec=%d/%d quads=[axOp=%d subOp=%d axCut=%d subCut=%d] greedy=[%d/%d (%.1f%%)] visCl=[tot=%d cull1=%d cull2=%d disCand=%d ovf=%d back=%d] compPrims=[p2a=%d p2bOp=%d cut1=%d cut2=%d] draws=[3a1=%d 3a2=%d 3b1=%d 3b2=%d] endHiZSkip=%s leafSolid=%d/%d (%.1f%%) clusters=%d lightPages=%d/%d lightEvict=%d lightUpd=%d gpuMs=[upDef=%.3f cull1=%.3f sort1=%.3f compact1=%.3f p3a_1=%.3f hiz2=%.3f cull2=%.3f sort2=%.3f compact2=%.3f p3a_2=%.3f p3b_1=%.3f p3b_2=%.3f hiz1_end=%.3f p4=%.3f res(clr=%.3f,6a=%.3f,6b=%.3f) comp=%.3f]",
                    fps,
                    avgCpuMs,
                    avgDmaKb,
                    active.lastVisibleSectionCount(),
                    active.loadedSectionCount(),
                    active.opaqueAxisQuadCount(),
                    active.opaqueSubVoxelQuadCount(),
                    active.cutoutAxisQuadCount(),
                    active.cutoutSubVoxelQuadCount(),
                    profileGreedyAxisQuadsSum,
                    profileRawAxisQuadsSum,
                    greedyPct,
                    active.lastTotalVisClusterCount(),
                    active.lastPass2aVisCount(),
                    active.lastPass2bVisCount(),
                    active.lastDisoccludedCandCount(),
                    active.lastVisibleOverflowCount(),
                    active.lastCulledBackfaceCount(),
                    active.lastPass2aTotalPrims(),
                    active.lastPass2bOpaquePrims(),
                    active.lastPass2aCutoutPrims(),
                    active.lastPass2bCutoutPrims(),
                    active.lastOpaque2aDraws(),
                    active.lastOpaque2bDraws(),
                    active.lastCutout2aDraws(),
                    active.lastCutout2bDraws(),
                    active.lastEndHiZSkipped(),
                    promotedLeaves,
                    totalLeaves,
                    leafSolidPct,
                    active.allocatedClusterCount(),
                    active.allocatedLightPages(),
                    active.maxLightPages(),
                    active.lightEvictionCount(),
                    active.lightUpdateCount(),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_UPLOAD_DEFRAG),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_2A_CULL),
                    active.getLastSortTimeMs(0),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_COMPACT_1),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_3A_OPAQUE),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_2B_HIZ),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_2B_CULL),
                    active.getLastSortTimeMs(1),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_COMPACT_2),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_P3A_2),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_P3B_1),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_P3B_2),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_END_HIZ),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_4_TILE_CLASSIFY),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_RES_CLEAR),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_RES_6A),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_RES_6B),
                    prof.getLastPassTimeMs(MvpRenderPipeline.PASS_9_COMPOSITE)
                )
            );
            lastProfileLogNs = now;
            profileFrameCount = 0;
            profileCpuSumNs = 0L;
            profileDmaBytesSum = 0L;
        }
    }

    private MinecraftTextureAndBiomeBridge getOrCreateMcBridgeHelper() {
        if (mcBridgeHelper == null) {
            mcBridgeHelper = new MinecraftTextureAndBiomeBridge();
        }
        return (MinecraftTextureAndBiomeBridge) mcBridgeHelper;
    }

    private void extractChunkBiomeColorsIfNeeded(MvpRenderPipeline active, int secX, int secY, int secZ) {
        if (!MC_RUNTIME_AVAILABLE || active.sectionTable() == null) {
            return;
        }
        if (getOrCreateMcBridgeHelper().extractChunkBiomeColorsIfNeeded(
            active,
            secX,
            secY,
            secZ,
            biomeGrassScratch,
            biomeFoliageScratch,
            biomeRingValid,
            biomeRingKeys
        )) {
            pendingBiomeCols++;
        }
    }

    private void syncSpritesToTextureArrays(MvpRenderPipeline active, int startId, int endId) {
        if (!MC_RUNTIME_AVAILABLE) {
            return;
        }
        long t0 = System.nanoTime();
        spriteUnpackSnapshot.capture();
        try {
            spriteUploadScratchPtr = getOrCreateMcBridgeHelper().syncSpritesToTextureArrays(
                active,
                materialMapper,
                uploadedSprites,
                spriteUploadScratchPtr,
                spriteUploadScratchBytesBox,
                startId,
                endId
            );
            pendingUploadedSprites += spriteUploadScratchBytesBox[1];
        } finally {
            spriteUnpackSnapshot.restore();
            pendingSectionUploadNs += System.nanoTime() - t0;
        }
    }

    private void destroyPipeline() {
        this.activeWorkerStaging = null;
        this.preRegisteredSectionIds.clear();
        clearLightDirtyQueue();
        this.uploadedSprites.clear();
        Arrays.fill(this.biomeRingValid, false);
        Arrays.fill(this.biomeRingKeys, 0L);
        if (this.spriteUploadScratchPtr != 0L) {
            MemoryUtil.nmemFree(this.spriteUploadScratchPtr);
            this.spriteUploadScratchPtr = 0L;
            this.spriteUploadScratchBytesBox[0] = 0;
        }
        cachedVisibilityManager = null;
        cachedVisibilityPredicate = null;
        if (pipeline != null) {
            try {
                pipeline.close();
            } finally {
                pipeline = null;
            }
        }
        pipelineInitAttempted = false;
        syncedMaterialCount = 0;
        resetFrameTracking();
    }
}
