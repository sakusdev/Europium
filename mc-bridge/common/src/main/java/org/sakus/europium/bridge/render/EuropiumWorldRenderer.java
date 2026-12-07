package org.sakus.europium.bridge.render;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.bridge.EuropiumConstants;
import org.sakus.europium.bridge.config.EuropiumConfig;
import org.sakus.europium.bridge.meshing.EuropiumSectionPayloadHolder;
import org.sakus.europium.bridge.meshing.SectionMeshPayload;
import org.sakus.europium.bridge.meshing.SpriteMaterialMapper;
import org.sakus.europium.coregl.buffer.WorkerStagingPool;
import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.coregl.state.GlPixelUnpackState;
import org.sakus.europium.pipeline.layer2.Layer2InstanceManager;
import org.sakus.europium.pipeline.mvp.MvpRenderPipeline;
import org.sakus.europium.pipeline.post.DrsController;
import org.sakus.europium.pipeline.section.CameraRelativeFrameState;
import org.sakus.europium.pipeline.section.SectionTableManager;
import org.sakus.europium.pipeline.shaderpack.LoadedShaderPack;
import org.sakus.europium.pipeline.shaderpack.ShaderPackLoader;
import org.sakus.europium.pipeline.shaderpack.ShaderPackManifest;
import org.sakus.europium.pipeline.texture.BiomeColorMapManager;
import org.sakus.europium.pipeline.translucent.TranslucentPassManager;
import com.mojang.blaze3d.pipeline.RenderTarget;
import me.jellysquid.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import me.jellysquid.mods.sodium.client.render.chunk.RenderSectionManager;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import me.jellysquid.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.StampedLock;

/**
 * Render-thread coordinator bridging Sodium 0.6.13 lifecycle & draw hooks into {@link MvpRenderPipeline}.
 *
 * <p>Maintains zero per-frame heap allocations via pre-allocated {@code float[16]} matrix scratch
 * buffers and never constructs GL 4.6 pipeline resources while {@code FALLBACK_SODIUM} is active.
 */
public final class EuropiumWorldRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(EuropiumConstants.MOD_NAME);
    private static final int DEFAULT_LIGHT_ENTRY = SectionInfoLayout.encodeUniformLightEntry(15, 0);
    private static final EuropiumWorldRenderer INSTANCE = new EuropiumWorldRenderer();

    private static final int BIOME_RING_CHUNKS = BiomeColorMapManager.DEFAULT_GRID_BLOCKS_XZ >>> 4;
    private static final int BIOME_RING_MASK = BIOME_RING_CHUNKS - 1;
    private static final int BIOME_RING_SLOTS = BIOME_RING_CHUNKS * BIOME_RING_CHUNKS;
    private static final int BIOME_RING_SLOT_MASK = BIOME_RING_SLOTS - 1;
    private static final int LIGHT_DIRTY_QUEUE_CAP = 8192;
    private volatile FlywheelFlushHook activeFlywheelHook;

    public interface FlywheelFlushHook {
        void flushToLayer2(double camX, double camY, double camZ);
    }

    public void setActiveFlywheelHook(FlywheelFlushHook hook) {
        this.activeFlywheelHook = hook;
    }

    public void clearActiveFlywheelHook(FlywheelFlushHook hook) {
        if (this.activeFlywheelHook == hook) {
            this.activeFlywheelHook = null;
        }
    }

    public boolean isLayer2EnabledForFlywheel() {
        return getOrLoadConfig().isLayer2Entities();
    }

    public Layer2InstanceManager getLayer2Manager() {
        MvpRenderPipeline active = this.pipeline;
        if (active == null) {
            return null;
        }
        if (!active.isLayer2Enabled() && getOrLoadConfig().isLayer2Entities()) {
            active.setLayer2Enabled(true);
        }
        return active.isLayer2Enabled() ? active.layer2Manager() : null;
    }
    private static final int LIGHT_DIRTY_QUEUE_MASK = LIGHT_DIRTY_QUEUE_CAP - 1;
    private static final int LIGHT_DRAIN_MICRO_BATCH = 8;
    public static final long FRAME_INGEST_BUDGET_NS = 2_500_000L;
    private static final boolean MC_RUNTIME_AVAILABLE = probeMinecraftRuntime();

    private static boolean probeMinecraftRuntime() {
        try {
            Class.forName("net.minecraft.core.BlockPos", false, EuropiumWorldRenderer.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private final SpriteMaterialMapper materialMapper = new SpriteMaterialMapper(SpriteMaterialMapper.DEFAULT_CAPACITY);
    private final PrimitiveSectionIdMap preRegisteredSectionIds = new PrimitiveSectionIdMap(4096);
    private final PendingUploadQueue pendingUploadQueue = new PendingUploadQueue(256);
    private final PendingEntryScratch pendingPollScratch = new PendingEntryScratch();
    private final Map<String, MinecraftTextureAndBiomeBridge.AllocatedSprite> uploadedSprites = new HashMap<>();

    // Pre-allocated render-thread matrix & biome scratch buffers (zero per-frame heap allocations)
    private final float[] currViewScratch = new float[16];
    private final float[] prevViewScratch = new float[16];
    private final float[] projScratch = new float[16];
    private final int[] biomeGrassScratch = new int[256];
    private final int[] biomeFoliageScratch = new int[256];
    private final boolean[] biomeRingValid = new boolean[BIOME_RING_SLOTS];
    private final long[] biomeRingKeys = new long[BIOME_RING_SLOTS];
    private final int[] biomeDirtySlotRing = new int[BIOME_RING_SLOTS];
    private final boolean[] biomeDirtyQueued = new boolean[BIOME_RING_SLOTS];
    private final long[] biomeDirtySlotKey = new long[BIOME_RING_SLOTS];
    private final int[] biomeDirtyFallbackY = new int[BIOME_RING_SLOTS];
    private int biomeDirtyHead;
    private int biomeDirtyTail;
    private int biomeDirtyCount;
    private final int[] spriteUploadScratchBytesBox = new int[2];
    private final GlPixelUnpackState.Snapshot spriteUnpackSnapshot = new GlPixelUnpackState.Snapshot();
    private long spriteUploadScratchPtr;
    private Object mcBridgeHelper;
    private final List<GarbageCollectorMXBean> gcBeans = ManagementFactory.getGarbageCollectorMXBeans();

    private final long[] lightDirtyRing = new long[LIGHT_DIRTY_QUEUE_CAP];
    private final long[] lightDrainScratch = new long[LIGHT_DRAIN_MICRO_BATCH];
    private final byte[] lightVoxelScratch = new byte[SectionInfoLayout.PAGE_VOXELS];
    private int lightDirtyHead;
    private int lightDirtyTail;
    private int lightDirtyCount;
    private long frameIngestUsedNs;

    private MvpRenderPipeline pipeline;
    private volatile WorkerStagingPool activeWorkerStaging;
    private volatile EuropiumConfig runtimeConfig;
    private String lastNonDefaultShaderPack;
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
    private double cachedSpikeThresholdMs = EuropiumBootstrap.DEFAULT_SPIKE_THRESHOLD_MS;

    EuropiumWorldRenderer() {
    }

    public static EuropiumWorldRenderer getInstance() {
        return INSTANCE;
    }

    public SpriteMaterialMapper materialMapper() {
        return materialMapper;
    }

    public WorkerStagingPool activeWorkerStaging() {
        return activeWorkerStaging;
    }

    public int getPreRegisteredSectionId(int secX, int secY, int secZ) {
        return preRegisteredSectionIds.get(packSectionKey(secX, secY, secZ), SectionTableManager.UNLOADED_SECTION_ID);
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

    public int lightDirtyQueueSize() {
        synchronized (lightDirtyRing) {
            return lightDirtyCount;
        }
    }

    private void drainLightDirtySections(
        MvpRenderPipeline active,
        int camSecX,
        int camSecY,
        int camSecZ,
        long budgetNs
    ) {
        long remainingNs = budgetNs - frameIngestUsedNs;
        if (remainingNs <= 0L) {
            return;
        }
        long t0 = System.nanoTime();
        long deadlineNs = t0 + remainingNs;
        try {
            if (!MC_RUNTIME_AVAILABLE) {
                return;
            }
            MinecraftTextureAndBiomeBridge bridge = getOrCreateMcBridgeHelper();
            while (System.nanoTime() < deadlineNs) {
                int popCount;
                synchronized (lightDirtyRing) {
                    if (lightDirtyCount == 0) {
                        break;
                    }
                    popCount = Math.min(lightDirtyCount, LIGHT_DRAIN_MICRO_BATCH);
                    for (int i = 0; i < popCount; i++) {
                        lightDrainScratch[i] = lightDirtyRing[(lightDirtyHead + i) & LIGHT_DIRTY_QUEUE_MASK];
                    }
                    lightDirtyHead = (lightDirtyHead + popCount) & LIGHT_DIRTY_QUEUE_MASK;
                    lightDirtyCount -= popCount;
                    if (lightDirtyCount == 0) {
                        lightDirtyHead = 0;
                        lightDirtyTail = 0;
                    }
                }
                Arrays.sort(lightDrainScratch, 0, popCount);
                pendingLightSections += bridge.drainLightDirtySections(
                    active, lightDrainScratch, popCount, lightVoxelScratch, camSecX, camSecY, camSecZ
                );
            }
        } finally {
            long dt = System.nanoTime() - t0;
            frameIngestUsedNs += dt;
            pendingLightUpdateNs += dt;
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
            long dt = System.nanoTime() - t0;
            frameIngestUsedNs += dt;
            pendingSectionUploadNs += dt;
        }
    }

    /**
     * Unloads a chunk section, cancels any pending deferred payload, and deactivates its GPU clusters
     * when Sodium removes it.
     */
    public void onSectionRemoved(int secX, int secY, int secZ) {
        long t0 = System.nanoTime();
        boolean trackTime = this.pipeline != null || RendererFallbackHooks.shouldInterceptMeshing();
        try {
            preRegisteredSectionIds.remove(packSectionKey(secX, secY, secZ));
            pendingUploadQueue.cancel(secX, secY, secZ);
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
                long dt = System.nanoTime() - t0;
                frameIngestUsedNs += dt;
                pendingSectionUploadNs += dt;
            }
        }
    }

    /**
     * Takes ownership of filtered {@link SectionMeshPayload} instances from Sodium's
     * {@code processChunkBuildResults} into a deduplicated deferred queue, then drains within
     * the shared {@code 2.5 ms} frame ingestion budget.
     */
    public void uploadSectionPayloads(List<ChunkBuildOutput> filteredResults) {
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
                ChunkBuildOutput buildOutput = filteredResults.get(i);
                if (buildOutput == null) {
                    continue;
                }
                EuropiumSectionPayloadHolder holder = (EuropiumSectionPayloadHolder) (Object) buildOutput;
                SectionMeshPayload payload = holder.europium$takePayload();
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
                pendingUploadQueue.enqueue(secX, secY, secZ, payload);
            }

            long usedBeforeDrain = System.nanoTime() - t0;
            frameIngestUsedNs += usedBeforeDrain;
            pendingSectionUploadNs += usedBeforeDrain;

            drainPendingUploadsWithinBudget(active, FRAME_INGEST_BUDGET_NS, true);
        } finally {
            // Drain time already accounted inside drainPendingUploadsWithinBudget
        }
    }

    /**
     * Removes and frees Sodium's redundant {@code SOLID} and {@code CUTOUT} vertex buffers from
     * filtered {@link ChunkBuildOutput} results once captured by our pipeline, leaving
     * {@code TRANSLUCENT}, {@code translucentData}, {@code info} (occlusion graph), and
     * {@code FALLBACK_SODIUM} completely untouched.
     */
    public static void suppressSodiumOpaqueAndCutoutMeshes(List<ChunkBuildOutput> filteredResults) {
        if (filteredResults == null || filteredResults.isEmpty()) {
            return;
        }
        for (int i = 0, n = filteredResults.size(); i < n; i++) {
            ChunkBuildOutput buildOutput = filteredResults.get(i);
            if (buildOutput == null) {
                continue;
            }
            Map<TerrainRenderPass, BuiltSectionMeshParts> meshes = buildOutput.meshes;
            if (meshes == null || meshes.isEmpty()) {
                continue;
            }
            try {
                BuiltSectionMeshParts solid = meshes.remove(DefaultTerrainRenderPasses.SOLID);
                if (solid != null && solid.getVertexData() != null) {
                    solid.getVertexData().free();
                }
                BuiltSectionMeshParts cutout = meshes.remove(DefaultTerrainRenderPasses.CUTOUT);
                if (cutout != null && cutout.getVertexData() != null) {
                    cutout.getVertexData().free();
                }
            } catch (UnsupportedOperationException ignored) {
                // Guard cleanly if a caller/mod supplies an unmodifiable mesh map.
            }
        }
    }

    public int drainPendingUploadsWithinBudget(MvpRenderPipeline active, long budgetNs, boolean ensureAtLeastOne) {
        if (pendingUploadQueue.isEmpty()) {
            return 0;
        }
        long t0 = System.nanoTime();
        long remainingNs = budgetNs - frameIngestUsedNs;
        long deadlineNs = t0 + Math.max(0L, remainingNs);
        int processed = 0;
        try {
            while ((processed == 0 && ensureAtLeastOne) || System.nanoTime() < deadlineNs) {
                if (!pendingUploadQueue.pollNext(pendingPollScratch)) {
                    break;
                }
                int secX = pendingPollScratch.secX;
                int secY = pendingPollScratch.secY;
                int secZ = pendingPollScratch.secZ;
                SectionMeshPayload payload = pendingPollScratch.payload;
                pendingPollScratch.payload = null;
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
                    if (payload != null) {
                        payload.close();
                    }
                }
                processed++;
            }
        } finally {
            long dt = System.nanoTime() - t0;
            frameIngestUsedNs += dt;
            pendingSectionUploadNs += dt;
        }
        return processed;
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
                active.translucentManager().removeSection(existingId);
                if (payload != null) {
                    applyPayloadLight(active, existingId, payload);
                    if (payload.solidMaskPtr() != 0L && payload.approxMaskPtr() != 0L) {
                        active.uploadSectionVoxelMasks(existingId, payload.solidMaskPtr(), payload.approxMaskPtr());
                    } else {
                        active.voxelMaskManager().clearSection(existingId);
                    }
                } else {
                    active.voxelMaskManager().clearSection(existingId);
                }
            } else if (payload != null && payload.voxelLight4096() != null) {
                int sectionId = active.sectionTable().loadSection(secX, secY, secZ, payload.sectionLightEntry());
                preRegisteredSectionIds.put(packSectionKey(secX, secY, secZ), sectionId);
                applyPayloadLight(active, sectionId, payload);
                if (payload.solidMaskPtr() != 0L && payload.approxMaskPtr() != 0L) {
                    active.uploadSectionVoxelMasks(sectionId, payload.solidMaskPtr(), payload.approxMaskPtr());
                } else {
                    active.voxelMaskManager().clearSection(sectionId);
                }
            }
            return;
        }

        int sectionId = active.sectionTable().getSectionId(secX, secY, secZ);
        if (sectionId == SectionTableManager.UNLOADED_SECTION_ID) {
            sectionId = active.sectionTable().loadSection(secX, secY, secZ, payload.sectionLightEntry());
        }
        applyPayloadLight(active, sectionId, payload);
        if (payload.solidMaskPtr() != 0L && payload.approxMaskPtr() != 0L) {
            active.uploadSectionVoxelMasks(sectionId, payload.solidMaskPtr(), payload.approxMaskPtr());
        } else {
            active.voxelMaskManager().clearSection(sectionId);
        }
        preRegisteredSectionIds.put(packSectionKey(secX, secY, secZ), sectionId);

        active.removeSectionGeometry(sectionId);
        active.translucentManager().removeSection(sectionId);
        payload.patchSectionId(sectionId);
        queueBiomeDirtyColumn(secX, secY, secZ);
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
        if (payload.translucentWaterCount() > 0) {
            active.translucentManager().addSectionQuads(
                sectionId, TranslucentPassManager.BUCKET_WATER_SSR, payload.translucentWaterPtr(), payload.translucentWaterCount()
            );
        }
        if (payload.translucentOitCount() > 0) {
            active.translucentManager().addSectionQuads(
                sectionId, TranslucentPassManager.BUCKET_OIT_TRANSLUCENT, payload.translucentOitPtr(), payload.translucentOitCount()
            );
        }
        if (payload.translucentAdditiveCount() > 0) {
            active.translucentManager().addSectionQuads(
                sectionId, TranslucentPassManager.BUCKET_ADDITIVE_SPECIAL, payload.translucentAdditivePtr(), payload.translucentAdditiveCount()
            );
        }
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
        for (int slot = 0; slot < SectionMeshPayload.AXIS_BUCKETS_PER_CATEGORY; slot++) {
            int bIdx = bucketBase + slot;
            int count = payload.axisBucketCount(bIdx);
            if (count <= 0) {
                continue;
            }
            int faceDir = slot < 6 ? slot : -1;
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
                    faceDir,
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
                    faceDir,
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
        frameIngestUsedNs = 0L;
        refreshBlockAtlasSpriteLookup();
    }

    private static void refreshBlockAtlasSpriteLookup() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getTextureManager() == null) {
                return;
            }
            AbstractTexture blockAtlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
            if (blockAtlas instanceof TextureAtlas ta) {
                org.sakus.europium.bridge.meshing.BlockAtlasSpriteLookup.updateFromAtlas(ta);
            }
        } catch (Throwable ignored) {
            // Headless / JUnit runs operate without a Minecraft client instance.
        }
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
        if (blockAtlas instanceof TextureAtlas ta) {
            org.sakus.europium.bridge.meshing.BlockAtlasSpriteLookup.updateFromAtlas(ta);
        }

        extractColumnMajor(matrices.modelView(), currViewScratch);
        extractColumnMajor(matrices.projection(), projScratch);

        ClientLevel level = mc.level;
        float partialTick = mc.getFrameTime();
        int currTick = level != null ? (int) level.getGameTime() : 0;
        float sunAngle = level != null ? level.getSunAngle(partialTick) : 0.35f;
        float rawSx = (float) -Math.sin(sunAngle);
        float rawSy = (float) Math.cos(sunAngle);
        float rawSz = 0.25f;
        float invSunLen = 1.0f / (float) Math.sqrt(rawSx * rawSx + rawSy * rawSy + rawSz * rawSz);
        float sunDirX = rawSx * invSunLen;
        float sunDirY = rawSy * invSunLen;
        float sunDirZ = rawSz * invSunLen;
        float skyBrightness = level != null ? level.getSkyDarken(partialTick) : 1.0f;

        MvpRenderPipeline active = ensurePipelineInitialized();
        if (active == null) {
            return;
        }
        if (level != null && mc.gameRenderer != null) {
            getOrCreateMcBridgeHelper().updateWorldEnvironmentAndDynamicLights(
                active,
                mc.gameRenderer.getMainCamera(),
                level,
                partialTick
            );
        }
        FlywheelFlushHook flwHook = this.activeFlywheelHook;
        if (flwHook != null && active.isLayer2Enabled()) {
            flwHook.flushToLayer2(camX, camY, camZ);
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

        drainPendingUploadsWithinBudget(active, FRAME_INGEST_BUDGET_NS, pendingUploadedSections == 0);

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
            active.frameState().camBlockZ() >> 4,
            FRAME_INGEST_BUDGET_NS
        );
        drainBiomeDirtyColumns(active, FRAME_INGEST_BUDGET_NS);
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

        EuropiumConfig cfg = getOrLoadConfig();
        boolean spikeLogEnabled = EuropiumBootstrap.isSpikeLogEnabled() || cfg.isSpikeLog() || cfg.isProfileLog();
        boolean profileLogEnabled = EuropiumBootstrap.isProfileLogEnabled() || cfg.isProfileLog();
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
        frameIngestUsedNs = 0L;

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

        MvpRenderPipeline activePipe = this.pipeline;
        boolean taauActive = activePipe != null && activePipe.isTaauDrsEnabled();
        float jx = taauActive ? DrsController.haltonJitterX(frameIndex) : 0.0f;
        float jy = taauActive ? DrsController.haltonJitterY(frameIndex) : 0.0f;
        float drsScale = taauActive ? activePipe.drsController().currentScale() : 1.0f;
        frameState.setLightingAndTiming(
            sunDirX,
            sunDirY,
            sunDirZ,
            sunIntensity,
            jx,
            jy,
            width,
            height,
            currTick,
            partialTick,
            drsScale,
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
        refreshBlockAtlasSpriteLookup();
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
        refreshBlockAtlasSpriteLookup();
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

            Path shaderCacheDir = EuropiumBootstrap.isShaderCacheEnabled() && mc.gameDirectory != null
                ? mc.gameDirectory.toPath().resolve("config").resolve("europium").resolve("shader-cache")
                : null;
            EuropiumConfig cfg = getOrLoadConfig();
            if (!"default".equals(cfg.shaderPack())) {
                this.lastNonDefaultShaderPack = cfg.shaderPack();
            }
            LoadedShaderPack activePack = loadConfiguredShaderPack(cfg.shaderPack());

            MvpRenderPipeline.Config pipelineCfg = new MvpRenderPipeline.Config(
                SectionTableManager.DEFAULT_MAX_SECTIONS,
                SpriteMaterialMapper.DEFAULT_CAPACITY,
                2_097_152,
                2_097_152,
                131_072,
                32L * 1024L * 1024L,
                shaderCacheDir,
                true
            ).withShaderPack(activePack);
            this.pipeline = new MvpRenderPipeline(width, height, pipelineCfg);
            this.pipeline.setFastStateGuard(true);
            this.pipeline.setDebugGroupsEnabled(EuropiumBootstrap.isGlDebugEnabled());
            this.pipeline.setProfilingEnabled(EuropiumBootstrap.isProfileLogEnabled() || cfg.isProfileLog());
            this.pipeline.setFusedResolveEnabled(cfg.isFusedResolve());
            this.pipeline.setHiZCullingEnabled(cfg.isHiZCulling());
            this.pipeline.setLeafSolidifyDistance(cfg.leafSolidifyDistance());
            this.pipeline.setStochasticAlphaEnabled(cfg.isStochasticAlpha());
            this.pipeline.setHybridShadowsEnabled(cfg.isHybridShadows());
            this.pipeline.setClusteredLightsEnabled(cfg.isClusteredLights());
            this.pipeline.setMotionVrsEnabled(cfg.isHybridShadows() || cfg.isClusteredLights());
            EuropiumBootstrap.setTranslucentPassEnabled(cfg.isTranslucentPass());
            this.pipeline.setTranslucentPassEnabled(cfg.isTranslucentPass());
            this.pipeline.setLayer2Enabled(cfg.isLayer2Entities());
            this.pipeline.setGpuParticlesEnabled(cfg.isGpuParticles());
            this.pipeline.setAtmosphereCloudsEnabled(cfg.isAtmosphereClouds());
            this.pipeline.setTaauDrsEnabled(cfg.isTaauDrs());
            boolean dhBlockingClipmaps = !EuropiumBootstrap.getDistantHorizonsCompat().shouldEnableVoxelClipmaps();
            this.pipeline.voxelClipmapCache().setDistantHorizonsLoaded(dhBlockingClipmaps);
            this.pipeline.setVoxelClipmapsEnabled(cfg.isVoxelClipmaps() && !dhBlockingClipmaps);
            this.pipeline.setTextureArraysEnabled(EuropiumBootstrap.isTextureArraysEnabled());
            this.pipeline.setBc7AllRes(EuropiumBootstrap.isBc7AllResEnabled());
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
                "Initialized Phase 1 MVP V-Buffer pipeline ({}x{}, maxMaterials={}, shaderCache={}, shaderPack={})",
                width,
                height,
                pipelineCfg.maxMaterials(),
                shaderCacheDir != null ? shaderCacheDir : "disabled",
                activePack != null
                    ? activePack.manifest().id() + " (" + activePack.sourceDescription() + ")"
                    : "default"
            );
            return this.pipeline;
        } catch (Throwable t) {
            LOGGER.error("Failed to initialize MvpRenderPipeline; locking FALLBACK_SODIUM", t);
            EuropiumBootstrap.forceFallbackSodium("MvpRenderPipeline initialization failed: " + t.getMessage());
            destroyPipeline();
            return null;
        }
    }

    public EuropiumConfig getOrLoadConfig() {
        EuropiumConfig current = this.runtimeConfig;
        if (current != null) {
            return current;
        }
        Path cfgPath = resolveConfigFilePath();
        EuropiumConfig loaded = EuropiumConfig.load(cfgPath);
        this.runtimeConfig = loaded;
        if (!"default".equals(loaded.shaderPack())) {
            this.lastNonDefaultShaderPack = loaded.shaderPack();
        }
        return loaded;
    }

    public Path getShaderPacksDirectory() {
        Minecraft mc = Minecraft.getInstance();
        Path dir = (mc != null && mc.gameDirectory != null)
            ? mc.gameDirectory.toPath().resolve("shaderpacks")
            : Path.of("shaderpacks");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        return dir;
    }

    public List<Path> getShaderPackSearchDirs() {
        List<Path> searchDirs = new ArrayList<>();
        String customDir = EuropiumBootstrap.getCustomShaderPacksDir();
        if (customDir != null) {
            searchDirs.add(Path.of(customDir));
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameDirectory != null) {
            searchDirs.add(mc.gameDirectory.toPath().resolve("shaderpacks"));
        }
        searchDirs.add(Path.of("local-shaderpacks"));
        return searchDirs;
    }

    public List<ShaderPackEntryInfo> listAvailableShaderPacks() {
        List<ShaderPackEntryInfo> entries = new ArrayList<>();
        entries.add(new ShaderPackEntryInfo(
            "default",
            "Default (Vanilla / Fastest)",
            "Europium",
            "Built-in",
            false,
            false,
            "builtin:default"
        ));
        List<Path> searchDirs = getShaderPackSearchDirs();
        ClassLoader cl = EuropiumWorldRenderer.class.getClassLoader();
        for (String id : ShaderPackLoader.listAvailablePackIds(searchDirs, cl)) {
            try {
                LoadedShaderPack loaded = ShaderPackLoader.resolvePack(id, searchDirs, cl);
                if (loaded == null) {
                    continue;
                }
                ShaderPackManifest m = loaded.manifest();
                boolean external = !loaded.sourceDescription().startsWith("classpath:");
                entries.add(new ShaderPackEntryInfo(
                    id,
                    m.name(),
                    m.author(),
                    m.license(),
                    loaded.hasPostShader(),
                    external,
                    loaded.sourceDescription()
                ));
            } catch (Exception ex) {
                LOGGER.warn("Skipping invalid shaderpack '{}': {}", id, ex.getMessage());
            }
        }
        return entries;
    }

    public String getActiveShaderPackId() {
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            LoadedShaderPack pack = active.activeShaderPack();
            return pack != null ? pack.manifest().id() : "default";
        }
        return getOrLoadConfig().shaderPack();
    }

    public ShaderPackApplyResult applyShaderPack(String packSpec) {
        EuropiumConfig cfg = getOrLoadConfig();
        String prevId = EuropiumConfig.normalizePackId(getActiveShaderPackId());
        boolean wasDefault = "default".equals(prevId);
        String normalizedId = EuropiumConfig.normalizePackId(packSpec);
        long t0 = System.nanoTime();
        try {
            LoadedShaderPack loaded = "default".equals(normalizedId)
                ? null
                : ShaderPackLoader.resolvePack(
                    normalizedId,
                    getShaderPackSearchDirs(),
                    EuropiumWorldRenderer.class.getClassLoader()
                );
            MvpRenderPipeline active = this.pipeline;
            if (active != null) {
                active.reloadShaderPack(loaded);
            }
            String persistedId = loaded != null ? normalizedId : "default";
            if (!"default".equals(persistedId)) {
                this.lastNonDefaultShaderPack = persistedId;
            }
            boolean lumenPack = loaded != null && "1".equals(loaded.manifest().defines().get("EUROPIUM_LUMEN"));
            if (lumenPack) {
                cfg.setAtmosphereClouds(true);
                cfg.setClusteredLights(true);
                cfg.setHybridShadows(true);
                cfg.setTranslucentPass(true);
                cfg.setTaauDrs(true);
                EuropiumBootstrap.setTranslucentPassEnabled(true);
                if (active != null) {
                    active.setAtmosphereCloudsEnabled(true);
                    active.setClusteredLightsEnabled(true);
                    active.setHybridShadowsEnabled(true);
                    active.setMotionVrsEnabled(true);
                    active.setTranslucentPassEnabled(true);
                    active.setTaauDrsEnabled(true);
                }
            } else if (loaded != null && wasDefault) {
                if (loaded.hasSkyShader()) {
                    cfg.setAtmosphereClouds(true);
                }
                cfg.setClusteredLights(true);
                cfg.setHybridShadows(true);
                cfg.setTranslucentPass(true);
                EuropiumBootstrap.setTranslucentPassEnabled(true);
                if (active != null) {
                    if (loaded.hasSkyShader()) {
                        active.setAtmosphereCloudsEnabled(true);
                    }
                    active.setClusteredLightsEnabled(true);
                    active.setHybridShadowsEnabled(true);
                    active.setMotionVrsEnabled(true);
                    active.setTranslucentPassEnabled(true);
                }
            } else if ("default".equals(persistedId) && !wasDefault) {
                cfg.setAtmosphereClouds(false);
                cfg.setClusteredLights(false);
                cfg.setHybridShadows(false);
                cfg.setTranslucentPass(false);
                cfg.setTaauDrs(false);
                EuropiumBootstrap.setTranslucentPassEnabled(false);
                if (active != null) {
                    active.setAtmosphereCloudsEnabled(false);
                    active.setClusteredLightsEnabled(false);
                    active.setHybridShadowsEnabled(false);
                    active.setMotionVrsEnabled(false);
                    active.setTranslucentPassEnabled(false);
                    active.setTaauDrsEnabled(false);
                }
            } else if (loaded != null && loaded.hasSkyShader() && !cfg.isAtmosphereClouds()) {
                cfg.setAtmosphereClouds(true);
                if (active != null) {
                    active.setAtmosphereCloudsEnabled(true);
                }
            }
            cfg.setShaderPack(persistedId);
            cfg.save();
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            String displayName = loaded != null ? loaded.manifest().name() : "Default (Vanilla / Fastest)";
            LOGGER.info("Applied shaderpack '{}' ({}) in {} ms", persistedId, displayName, elapsedMs);
            return new ShaderPackApplyResult(true, persistedId, displayName, elapsedMs, "Applied: " + displayName);
        } catch (Exception ex) {
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            LOGGER.warn("Failed to apply shaderpack '{}': {}", packSpec, ex.getMessage());
            return new ShaderPackApplyResult(false, normalizedId, normalizedId, elapsedMs, "Failed: " + ex.getMessage());
        }
    }

    public boolean shouldSuppressVanillaClouds() {
        MvpRenderPipeline active = this.pipeline;
        return active != null
            && active.isCustomSkyActive()
            && active.environmentState().dimensionId() == 0.0f;
    }

    public ShaderPackApplyResult toggleShaderPackQuick() {
        String activeId = getActiveShaderPackId();
        if (!"default".equals(activeId)) {
            this.lastNonDefaultShaderPack = activeId;
            return applyShaderPack("default");
        }
        String candidate = this.lastNonDefaultShaderPack;
        if (candidate == null || "default".equals(candidate)) {
            for (ShaderPackEntryInfo entry : listAvailableShaderPacks()) {
                if (!"default".equals(entry.id())) {
                    candidate = entry.id();
                    break;
                }
            }
        }
        if (candidate == null) {
            return new ShaderPackApplyResult(false, "default", "Default", 0L, "No shaderpack installed");
        }
        return applyShaderPack(candidate);
    }

    public void setFusedResolveEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setFusedResolve(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setFusedResolveEnabled(enabled);
        }
    }

    public void setHiZCullingEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setHiZCulling(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setHiZCullingEnabled(enabled);
        }
    }

    public void setLeafSolidifyDistance(float meters) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setLeafSolidifyDistance(meters);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setLeafSolidifyDistance(cfg.leafSolidifyDistance());
        }
    }

    public void setStochasticAlphaEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setStochasticAlpha(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setStochasticAlphaEnabled(enabled);
        }
    }

    public void setProfileLogEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setProfileLog(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setProfilingEnabled(EuropiumBootstrap.isProfileLogEnabled() || enabled);
        }
    }

    public void setHybridShadowsEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setHybridShadows(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setHybridShadowsEnabled(enabled);
            active.setMotionVrsEnabled(enabled || cfg.isClusteredLights());
        }
    }

    public void setClusteredLightsEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setClusteredLights(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setClusteredLightsEnabled(enabled);
            active.setMotionVrsEnabled(enabled || cfg.isHybridShadows());
        }
    }

    public void setTranslucentPassEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setTranslucentPass(enabled);
        cfg.save();
        EuropiumBootstrap.setTranslucentPassEnabled(enabled);
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setTranslucentPassEnabled(enabled);
        }
    }

    public void setLayer2EntitiesEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setLayer2Entities(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setLayer2Enabled(enabled);
        }
    }

    public void setGpuParticlesEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setGpuParticles(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setGpuParticlesEnabled(enabled);
        }
    }

    public void setAtmosphereCloudsEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setAtmosphereClouds(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setAtmosphereCloudsEnabled(enabled);
        }
    }

    public void setTaauDrsEnabled(boolean enabled) {
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setTaauDrs(enabled);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.setTaauDrsEnabled(enabled);
        }
    }

    public void setVoxelClipmapsEnabled(boolean enabled) {
        boolean dhBlockingClipmaps = !EuropiumBootstrap.getDistantHorizonsCompat().shouldEnableVoxelClipmaps();
        boolean effective = enabled && !dhBlockingClipmaps;
        EuropiumConfig cfg = getOrLoadConfig();
        cfg.setVoxelClipmaps(effective);
        cfg.save();
        MvpRenderPipeline active = this.pipeline;
        if (active != null) {
            active.voxelClipmapCache().setDistantHorizonsLoaded(dhBlockingClipmaps);
            active.setVoxelClipmapsEnabled(effective);
        }
    }

    public MvpRenderPipeline activePipeline() {
        return pipeline;
    }

    public record ShaderPackEntryInfo(
        String id,
        String displayName,
        String author,
        String license,
        boolean hasPostShader,
        boolean external,
        String sourceDescription
    ) {
    }

    public record ShaderPackApplyResult(
        boolean success,
        String packId,
        String displayName,
        long elapsedMs,
        String message
    ) {
    }

    private static Path resolveConfigFilePath() {
        if (!MC_RUNTIME_AVAILABLE) {
            return Path.of("config").resolve("europium").resolve("config.properties");
        }
        Minecraft mc = Minecraft.getInstance();
        Path base = (mc != null && mc.gameDirectory != null) ? mc.gameDirectory.toPath() : Path.of(".");
        return base.resolve("config").resolve("europium").resolve("config.properties");
    }

    private LoadedShaderPack loadConfiguredShaderPack(String packSpec) {
        if (packSpec == null || "default".equals(EuropiumConfig.normalizePackId(packSpec))) {
            return null;
        }
        try {
            return ShaderPackLoader.resolvePack(
                packSpec,
                getShaderPackSearchDirs(),
                EuropiumWorldRenderer.class.getClassLoader()
            );
        } catch (Exception ex) {
            LOGGER.warn(
                "Failed to load shaderpack '{}' (falling back to built-in default shading): {}",
                packSpec,
                ex.getMessage()
            );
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
        frameIngestUsedNs = 0L;
        cachedSpikeThresholdProp = System.getProperty(EuropiumBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        cachedSpikeThresholdMs = EuropiumBootstrap.getSpikeThresholdMs();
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
        String prop = System.getProperty(EuropiumBootstrap.SPIKE_THRESHOLD_MS_PROPERTY);
        if (prop != cachedSpikeThresholdProp) {
            cachedSpikeThresholdProp = prop;
            cachedSpikeThresholdMs = EuropiumBootstrap.getSpikeThresholdMs();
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
                    "Profile: fps=%.1f cpu=%.2fms dma=%.1fKB/f visSec=%d/%d quads=[axOp=%d subOp=%d axCut=%d subCut=%d] greedy=[%d/%d (%.1f%%)] visCl=[tot=%d cull1=%d cull2=%d disCand=%d ovf=%d back=%d] compPrims=[p2a=%d p2bOp=%d cut1=%d cut2=%d] draws=[3a1=%d 3a2=%d 3b1=%d 3b2=%d] endHiZSkip=%s leafSolid=%d/%d (%.1f%%) clusters=%d lightPages=%d/%d lightEvict=%d lightUpd=%d l2Inst=%d l3Verts=%d gpuMs=[upDef=%.3f cull1=%.3f sort1=%.3f compact1=%.3f p3a_1=%.3f hiz2=%.3f cull2=%.3f sort2=%.3f compact2=%.3f p3a_2=%.3f p3b_1=%.3f p3b_2=%.3f hiz1_end=%.3f p4=%.3f res(clr=%.3f,6a=%.3f,6b=%.3f) p8_l2=%.3f comp=%.3f]",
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
                    active.lastLayer2InstanceCount(),
                    active.lastLayer3VertexCount(),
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
                    Math.max(0.0, prof.getLastPassTimeMs(MvpRenderPipeline.SUB_RES_CLEAR)),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_RES_6A),
                    prof.getLastPassTimeMs(MvpRenderPipeline.SUB_RES_6B),
                    active.lastPass8Layer2Ms(),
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

    private void queueBiomeDirtyColumn(int secX, int secY, int secZ) {
        if (!MC_RUNTIME_AVAILABLE) {
            return;
        }
        enqueueBiomeDirtyColumnSlot(secX, secY, secZ);
    }

    public void enqueueBiomeDirtyColumnSlot(int secX, int secY, int secZ) {
        int slot = ((secZ & BIOME_RING_MASK) * BIOME_RING_CHUNKS) | (secX & BIOME_RING_MASK);
        long chunkKey = (((long) secX) << 32) | (secZ & 0xFFFFFFFFL);
        if (biomeRingValid[slot] && biomeRingKeys[slot] == chunkKey) {
            return;
        }
        if (biomeDirtyQueued[slot]) {
            biomeDirtySlotKey[slot] = chunkKey;
            biomeDirtyFallbackY[slot] = secY;
            return;
        }
        biomeDirtyQueued[slot] = true;
        biomeDirtySlotKey[slot] = chunkKey;
        biomeDirtyFallbackY[slot] = secY;
        biomeDirtySlotRing[biomeDirtyTail] = slot;
        biomeDirtyTail = (biomeDirtyTail + 1) & BIOME_RING_SLOT_MASK;
        biomeDirtyCount++;
    }

    private void clearBiomeDirtyQueue() {
        biomeDirtyHead = 0;
        biomeDirtyTail = 0;
        biomeDirtyCount = 0;
        Arrays.fill(biomeDirtyQueued, false);
        Arrays.fill(biomeDirtySlotKey, 0L);
        Arrays.fill(biomeDirtyFallbackY, 0);
    }

    public int biomeDirtyQueueSize() {
        return biomeDirtyCount;
    }

    private void drainBiomeDirtyColumns(MvpRenderPipeline active, long budgetNs) {
        if (!MC_RUNTIME_AVAILABLE || biomeDirtyCount == 0 || active.sectionTable() == null) {
            return;
        }
        long remainingNs = budgetNs - frameIngestUsedNs;
        if (remainingNs <= 0L) {
            return;
        }
        long t0 = System.nanoTime();
        long deadlineNs = t0 + remainingNs;
        try {
            while (biomeDirtyCount > 0 && System.nanoTime() < deadlineNs) {
                int slot = biomeDirtySlotRing[biomeDirtyHead];
                biomeDirtyHead = (biomeDirtyHead + 1) & BIOME_RING_SLOT_MASK;
                biomeDirtyCount--;
                biomeDirtyQueued[slot] = false;
                long chunkKey = biomeDirtySlotKey[slot];
                int secX = (int) (chunkKey >> 32);
                int secZ = (int) chunkKey;
                int secY = biomeDirtyFallbackY[slot];
                extractChunkBiomeColorsIfNeeded(active, secX, secY, secZ);
            }
        } finally {
            long dt = System.nanoTime() - t0;
            frameIngestUsedNs += dt;
            pendingSectionUploadNs += dt;
        }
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
        this.pendingUploadQueue.clearAndCloseAll();
        clearLightDirtyQueue();
        clearBiomeDirtyQueue();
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

    // --- Package-private test hooks & zero-alloc primitive data structures ---

    public void enqueuePendingUploadForTest(int secX, int secY, int secZ, SectionMeshPayload payload) {
        pendingUploadQueue.enqueue(secX, secY, secZ, payload);
    }

    public int pendingUploadCount() {
        return pendingUploadQueue.size();
    }

    public long pendingUploadBytes() {
        return pendingUploadQueue.queuedBytes();
    }

    public void resetFrameIngestBudgetForTest() {
        frameIngestUsedNs = 0L;
    }

    public void preRegisterSectionIdForTest(int secX, int secY, int secZ, int sectionId) {
        preRegisteredSectionIds.put(packSectionKey(secX, secY, secZ), sectionId);
    }

    public void removePreRegisteredSectionIdForTest(int secX, int secY, int secZ) {
        preRegisteredSectionIds.remove(packSectionKey(secX, secY, secZ));
    }

    @FunctionalInterface
    public interface LightSectionTestConsumer {
        void accept(int secX, int secY, int secZ);
    }

    public int drainLightDirtyForTest(long budgetNs, LightSectionTestConsumer consumer) {
        long remainingNs = budgetNs - frameIngestUsedNs;
        if (remainingNs <= 0L) {
            return 0;
        }
        long t0 = System.nanoTime();
        long deadlineNs = t0 + remainingNs;
        int consumed = 0;
        try {
            while (System.nanoTime() < deadlineNs) {
                int popCount;
                synchronized (lightDirtyRing) {
                    if (lightDirtyCount == 0) {
                        break;
                    }
                    popCount = Math.min(lightDirtyCount, LIGHT_DRAIN_MICRO_BATCH);
                    for (int i = 0; i < popCount; i++) {
                        lightDrainScratch[i] = lightDirtyRing[(lightDirtyHead + i) & LIGHT_DIRTY_QUEUE_MASK];
                    }
                    lightDirtyHead = (lightDirtyHead + popCount) & LIGHT_DIRTY_QUEUE_MASK;
                    lightDirtyCount -= popCount;
                    if (lightDirtyCount == 0) {
                        lightDirtyHead = 0;
                        lightDirtyTail = 0;
                    }
                }
                for (int i = 0; i < popCount; i++) {
                    long key = lightDrainScratch[i];
                    consumer.accept(unpackSectionX(key), unpackSectionY(key), unpackSectionZ(key));
                    consumed++;
                }
            }
        } finally {
            frameIngestUsedNs += System.nanoTime() - t0;
        }
        return consumed;
    }

    @FunctionalInterface
    public interface BiomeColumnTestConsumer {
        void accept(int secX, int secY, int secZ);
    }

    public int drainBiomeDirtyForTest(long budgetNs, BiomeColumnTestConsumer consumer) {
        long remainingNs = budgetNs - frameIngestUsedNs;
        if (remainingNs <= 0L || biomeDirtyCount == 0) {
            return 0;
        }
        long t0 = System.nanoTime();
        long deadlineNs = t0 + remainingNs;
        int consumed = 0;
        try {
            while (biomeDirtyCount > 0 && System.nanoTime() < deadlineNs) {
                int slot = biomeDirtySlotRing[biomeDirtyHead];
                biomeDirtyHead = (biomeDirtyHead + 1) & BIOME_RING_SLOT_MASK;
                biomeDirtyCount--;
                biomeDirtyQueued[slot] = false;
                long chunkKey = biomeDirtySlotKey[slot];
                consumer.accept((int) (chunkKey >> 32), biomeDirtyFallbackY[slot], (int) chunkKey);
                consumed++;
            }
        } finally {
            frameIngestUsedNs += System.nanoTime() - t0;
        }
        return consumed;
    }

    /**
     * Thread-safe, zero-boxing open-address {@code long -> int} map protected by {@link StampedLock}
     * with optimistic reads for meshing worker lookups.
     */
    static final class PrimitiveSectionIdMap {
        private static final byte EMPTY = 0;
        private static final byte OCCUPIED = 1;
        private static final byte TOMBSTONE = 2;

        private final StampedLock lock = new StampedLock();
        private long[] keys;
        private int[] values;
        private byte[] states;
        private int mask;
        private int size;
        private int usedSlots;

        PrimitiveSectionIdMap(int initialCapacity) {
            int cap = tableSizeFor(initialCapacity);
            this.keys = new long[cap];
            this.values = new int[cap];
            this.states = new byte[cap];
            this.mask = cap - 1;
        }

        int get(long key, int defaultValue) {
            long stamp = lock.tryOptimisticRead();
            long[] k = this.keys;
            byte[] st = this.states;
            int[] v = this.values;
            int m = this.mask;
            int res = probeGet(k, st, v, m, key, defaultValue);
            if (lock.validate(stamp)) {
                return res;
            }
            stamp = lock.readLock();
            try {
                return probeGet(this.keys, this.states, this.values, this.mask, key, defaultValue);
            } finally {
                lock.unlockRead(stamp);
            }
        }

        private static int probeGet(long[] k, byte[] st, int[] v, int m, long key, int defaultValue) {
            int idx = mix64(key) & m;
            for (int probe = 0; probe <= m; probe++) {
                byte state = st[idx];
                if (state == EMPTY) {
                    return defaultValue;
                }
                if (state == OCCUPIED && k[idx] == key) {
                    return v[idx];
                }
                idx = (idx + 1) & m;
            }
            return defaultValue;
        }

        void put(long key, int value) {
            long stamp = lock.writeLock();
            try {
                if ((usedSlots + 1) * 4 >= keys.length * 3) {
                    int newCap = (size * 2 < keys.length) ? keys.length : (keys.length << 1);
                    rehash(newCap);
                }
                int idx = mix64(key) & mask;
                int firstTombstone = -1;
                while (true) {
                    byte state = states[idx];
                    if (state == EMPTY) {
                        int target = firstTombstone >= 0 ? firstTombstone : idx;
                        if (states[target] == EMPTY) {
                            usedSlots++;
                        }
                        keys[target] = key;
                        values[target] = value;
                        states[target] = OCCUPIED;
                        size++;
                        return;
                    }
                    if (state == OCCUPIED && keys[idx] == key) {
                        values[idx] = value;
                        return;
                    }
                    if (state == TOMBSTONE && firstTombstone < 0) {
                        firstTombstone = idx;
                    }
                    idx = (idx + 1) & mask;
                }
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        void remove(long key) {
            long stamp = lock.writeLock();
            try {
                int idx = mix64(key) & mask;
                for (int probe = 0; probe <= mask; probe++) {
                    byte state = states[idx];
                    if (state == EMPTY) {
                        return;
                    }
                    if (state == OCCUPIED && keys[idx] == key) {
                        states[idx] = TOMBSTONE;
                        size--;
                        return;
                    }
                    idx = (idx + 1) & mask;
                }
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        void clear() {
            long stamp = lock.writeLock();
            try {
                Arrays.fill(states, EMPTY);
                size = 0;
                usedSlots = 0;
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        private void rehash(int newCap) {
            long[] oldKeys = keys;
            int[] oldValues = values;
            byte[] oldStates = states;

            long[] nextKeys = new long[newCap];
            int[] nextValues = new int[newCap];
            byte[] nextStates = new byte[newCap];
            int nextMask = newCap - 1;
            int nextSize = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStates[i] == OCCUPIED) {
                    long key = oldKeys[i];
                    int idx = mix64(key) & nextMask;
                    while (nextStates[idx] == OCCUPIED) {
                        idx = (idx + 1) & nextMask;
                    }
                    nextKeys[idx] = key;
                    nextValues[idx] = oldValues[i];
                    nextStates[idx] = OCCUPIED;
                    nextSize++;
                }
            }
            this.keys = nextKeys;
            this.values = nextValues;
            this.states = nextStates;
            this.mask = nextMask;
            this.size = nextSize;
            this.usedSlots = nextSize;
        }

        private static int mix64(long z) {
            z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
            z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
            return (int) (z ^ (z >>> 33));
        }

        private static int tableSizeFor(int cap) {
            int n = Math.max(16, cap);
            int highest = Integer.highestOneBit(n);
            return n == highest ? n : (highest << 1);
        }
    }

    private static final class PendingEntryScratch {
        int secX;
        int secY;
        int secZ;
        SectionMeshPayload payload;
    }

    /**
     * Render-thread-only zero-churn deduplicated FIFO queue of pending {@link SectionMeshPayload}
     * uploads keyed by packed section coordinates.
     */
    private static final class PendingUploadQueue {
        private static final byte EMPTY = 0;
        private static final byte OCCUPIED = 1;
        private static final byte TOMBSTONE = 2;

        private long[] mapKeys;
        private int[] mapSlots;
        private byte[] mapStates;
        private int mapMask;
        private int mapSize;
        private int mapUsedSlots;

        private long[] entryKeys;
        private int[] entrySecX;
        private int[] entrySecY;
        private int[] entrySecZ;
        private SectionMeshPayload[] entryPayloads;
        private boolean[] entryActive;
        private int allocatedSlots;

        private int[] freeSlots;
        private int freeTop;

        private int[] fifoRing;
        private int fifoHead;
        private int fifoTail;
        private int fifoCount;

        private long queuedBytes;

        PendingUploadQueue(int initialCapacity) {
            int cap = Math.max(16, Integer.highestOneBit(Math.max(16, initialCapacity) - 1) << 1);
            int mapCap = cap << 1;
            this.mapKeys = new long[mapCap];
            this.mapSlots = new int[mapCap];
            this.mapStates = new byte[mapCap];
            this.mapMask = mapCap - 1;

            this.entryKeys = new long[cap];
            this.entrySecX = new int[cap];
            this.entrySecY = new int[cap];
            this.entrySecZ = new int[cap];
            this.entryPayloads = new SectionMeshPayload[cap];
            this.entryActive = new boolean[cap];
            this.freeSlots = new int[cap];
            this.fifoRing = new int[cap];
        }

        boolean isEmpty() {
            return mapSize == 0;
        }

        int size() {
            return mapSize;
        }

        long queuedBytes() {
            return queuedBytes;
        }

        void enqueue(int secX, int secY, int secZ, SectionMeshPayload payload) {
            long key = packSectionKey(secX, secY, secZ);
            int existingSlot = findSlot(key);
            if (existingSlot >= 0) {
                SectionMeshPayload prev = entryPayloads[existingSlot];
                if (prev != null && prev != payload) {
                    queuedBytes -= prev.hostByteSize();
                    prev.close();
                }
                if (prev != payload && payload != null) {
                    queuedBytes += payload.hostByteSize();
                }
                entrySecX[existingSlot] = secX;
                entrySecY[existingSlot] = secY;
                entrySecZ[existingSlot] = secZ;
                entryPayloads[existingSlot] = payload;
                return;
            }

            int slot = allocEntrySlot();
            entryKeys[slot] = key;
            entrySecX[slot] = secX;
            entrySecY[slot] = secY;
            entrySecZ[slot] = secZ;
            entryPayloads[slot] = payload;
            entryActive[slot] = true;
            if (payload != null) {
                queuedBytes += payload.hostByteSize();
            }
            insertMap(key, slot);
            pushFifo(slot);
        }

        void cancel(int secX, int secY, int secZ) {
            long key = packSectionKey(secX, secY, secZ);
            int slot = removeMap(key);
            if (slot < 0) {
                return;
            }
            entryActive[slot] = false;
            SectionMeshPayload payload = entryPayloads[slot];
            if (payload != null) {
                entryPayloads[slot] = null;
                queuedBytes -= payload.hostByteSize();
                payload.close();
            }
        }

        boolean pollNext(PendingEntryScratch out) {
            while (fifoCount > 0) {
                int slot = fifoRing[fifoHead];
                fifoHead = (fifoHead + 1) & (fifoRing.length - 1);
                fifoCount--;
                if (!entryActive[slot]) {
                    freeSlots[freeTop++] = slot;
                    continue;
                }
                entryActive[slot] = false;
                removeMap(entryKeys[slot]);
                out.secX = entrySecX[slot];
                out.secY = entrySecY[slot];
                out.secZ = entrySecZ[slot];
                SectionMeshPayload payload = entryPayloads[slot];
                entryPayloads[slot] = null;
                if (payload != null) {
                    queuedBytes -= payload.hostByteSize();
                }
                out.payload = payload;
                freeSlots[freeTop++] = slot;
                return true;
            }
            return false;
        }

        void clearAndCloseAll() {
            for (int i = 0; i < allocatedSlots; i++) {
                entryActive[i] = false;
                SectionMeshPayload payload = entryPayloads[i];
                if (payload != null) {
                    entryPayloads[i] = null;
                    payload.close();
                }
            }
            allocatedSlots = 0;
            freeTop = 0;
            fifoHead = 0;
            fifoTail = 0;
            fifoCount = 0;
            queuedBytes = 0L;
            Arrays.fill(mapStates, EMPTY);
            mapSize = 0;
            mapUsedSlots = 0;
        }

        private int allocEntrySlot() {
            if (freeTop > 0) {
                return freeSlots[--freeTop];
            }
            if (allocatedSlots >= entryKeys.length) {
                int newCap = entryKeys.length << 1;
                entryKeys = Arrays.copyOf(entryKeys, newCap);
                entrySecX = Arrays.copyOf(entrySecX, newCap);
                entrySecY = Arrays.copyOf(entrySecY, newCap);
                entrySecZ = Arrays.copyOf(entrySecZ, newCap);
                entryPayloads = Arrays.copyOf(entryPayloads, newCap);
                entryActive = Arrays.copyOf(entryActive, newCap);
                freeSlots = Arrays.copyOf(freeSlots, newCap);
            }
            return allocatedSlots++;
        }

        private void pushFifo(int slot) {
            if (fifoCount >= fifoRing.length) {
                int oldCap = fifoRing.length;
                int newCap = oldCap << 1;
                int[] next = new int[newCap];
                for (int i = 0; i < fifoCount; i++) {
                    next[i] = fifoRing[(fifoHead + i) & (oldCap - 1)];
                }
                fifoRing = next;
                fifoHead = 0;
                fifoTail = fifoCount;
            }
            fifoRing[fifoTail] = slot;
            fifoTail = (fifoTail + 1) & (fifoRing.length - 1);
            fifoCount++;
        }

        private int findSlot(long key) {
            int idx = PrimitiveSectionIdMap.mix64(key) & mapMask;
            for (int probe = 0; probe <= mapMask; probe++) {
                byte st = mapStates[idx];
                if (st == EMPTY) {
                    return -1;
                }
                if (st == OCCUPIED && mapKeys[idx] == key) {
                    return mapSlots[idx];
                }
                idx = (idx + 1) & mapMask;
            }
            return -1;
        }

        private void insertMap(long key, int slot) {
            if ((mapUsedSlots + 1) * 4 >= mapKeys.length * 3) {
                int newCap = (mapSize * 2 < mapKeys.length) ? mapKeys.length : (mapKeys.length << 1);
                rehashMap(newCap);
            }
            int idx = PrimitiveSectionIdMap.mix64(key) & mapMask;
            int firstTombstone = -1;
            while (true) {
                byte st = mapStates[idx];
                if (st == EMPTY) {
                    int target = firstTombstone >= 0 ? firstTombstone : idx;
                    if (mapStates[target] == EMPTY) {
                        mapUsedSlots++;
                    }
                    mapKeys[target] = key;
                    mapSlots[target] = slot;
                    mapStates[target] = OCCUPIED;
                    mapSize++;
                    return;
                }
                if (st == OCCUPIED && mapKeys[idx] == key) {
                    mapSlots[idx] = slot;
                    return;
                }
                if (st == TOMBSTONE && firstTombstone < 0) {
                    firstTombstone = idx;
                }
                idx = (idx + 1) & mapMask;
            }
        }

        private int removeMap(long key) {
            int idx = PrimitiveSectionIdMap.mix64(key) & mapMask;
            for (int probe = 0; probe <= mapMask; probe++) {
                byte st = mapStates[idx];
                if (st == EMPTY) {
                    return -1;
                }
                if (st == OCCUPIED && mapKeys[idx] == key) {
                    mapStates[idx] = TOMBSTONE;
                    mapSize--;
                    return mapSlots[idx];
                }
                idx = (idx + 1) & mapMask;
            }
            return -1;
        }

        private void rehashMap(int newCap) {
            long[] oldKeys = mapKeys;
            int[] oldSlots = mapSlots;
            byte[] oldStates = mapStates;

            long[] nextKeys = new long[newCap];
            int[] nextSlots = new int[newCap];
            byte[] nextStates = new byte[newCap];
            int nextMask = newCap - 1;
            int nextSize = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldStates[i] == OCCUPIED) {
                    long key = oldKeys[i];
                    int idx = PrimitiveSectionIdMap.mix64(key) & nextMask;
                    while (nextStates[idx] == OCCUPIED) {
                        idx = (idx + 1) & nextMask;
                    }
                    nextKeys[idx] = key;
                    nextSlots[idx] = oldSlots[i];
                    nextStates[idx] = OCCUPIED;
                    nextSize++;
                }
            }
            this.mapKeys = nextKeys;
            this.mapSlots = nextSlots;
            this.mapStates = nextStates;
            this.mapMask = nextMask;
            this.mapSize = nextSize;
            this.mapUsedSlots = nextSize;
        }
    }
}
