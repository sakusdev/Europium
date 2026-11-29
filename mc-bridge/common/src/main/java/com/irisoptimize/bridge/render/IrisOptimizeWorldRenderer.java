package com.irisoptimize.bridge.render;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.IrisOptimizeConstants;
import com.irisoptimize.bridge.meshing.IrisOptSectionPayloadHolder;
import com.irisoptimize.bridge.meshing.SectionMeshPayload;
import com.irisoptimize.bridge.meshing.SpriteMaterialMapper;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.pipeline.mvp.MvpRenderPipeline;
import com.irisoptimize.pipeline.section.SectionTableManager;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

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

    private final SpriteMaterialMapper materialMapper = new SpriteMaterialMapper(SpriteMaterialMapper.DEFAULT_CAPACITY);

    // Pre-allocated render-thread matrix scratch buffers (zero per-frame heap allocations)
    private final float[] currViewScratch = new float[16];
    private final float[] prevViewScratch = new float[16];
    private final float[] projScratch = new float[16];

    private MvpRenderPipeline pipeline;
    private boolean pipelineInitAttempted;
    private int syncedMaterialCount;
    private boolean hasPrevFrame;
    private double prevCamX;
    private double prevCamY;
    private double prevCamZ;
    private int frameIndex;

    private IrisOptimizeWorldRenderer() {
    }

    public static IrisOptimizeWorldRenderer getInstance() {
        return INSTANCE;
    }

    public SpriteMaterialMapper materialMapper() {
        return materialMapper;
    }

    /**
     * Registers a chunk section on the render thread when Sodium adds it.
     */
    public void onSectionAdded(int secX, int secY, int secZ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        MvpRenderPipeline active = ensurePipelineInitialized();
        if (active == null) {
            return;
        }
        if (active.sectionTable().getSectionId(secX, secY, secZ) == SectionTableManager.UNLOADED_SECTION_ID) {
            active.sectionTable().loadSection(secX, secY, secZ, DEFAULT_LIGHT_ENTRY);
        }
    }

    /**
     * Unloads a chunk section and deactivates its GPU clusters when Sodium removes it.
     */
    public void onSectionRemoved(int secX, int secY, int secZ) {
        MvpRenderPipeline active = this.pipeline;
        if (active == null) {
            return;
        }
        int sectionId = active.sectionTable().getSectionId(secX, secY, secZ);
        if (sectionId != SectionTableManager.UNLOADED_SECTION_ID) {
            active.removeSectionGeometry(sectionId);
            active.sectionTable().unloadSectionById(sectionId);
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
            if (payload == null) {
                continue;
            }
            try {
                int sectionId = active.sectionTable().getSectionId(
                    payload.secX(),
                    payload.secY(),
                    payload.secZ()
                );
                if (sectionId == SectionTableManager.UNLOADED_SECTION_ID) {
                    sectionId = active.sectionTable().loadSection(
                        payload.secX(),
                        payload.secY(),
                        payload.secZ(),
                        DEFAULT_LIGHT_ENTRY
                    );
                }

                active.removeSectionGeometry(sectionId);
                if (!payload.isEmpty()) {
                    payload.patchSectionId(sectionId);
                    if (payload.axisOpaqueCount() > 0) {
                        active.uploadAxisQuads(sectionId, payload.axisOpaquePtr(), payload.axisOpaqueCount(), false);
                    }
                    if (payload.axisCutoutCount() > 0) {
                        active.uploadAxisQuads(sectionId, payload.axisCutoutPtr(), payload.axisCutoutCount(), true);
                    }
                    if (payload.subVoxelOpaqueCount() > 0) {
                        active.uploadSubVoxelQuads(
                            sectionId,
                            payload.subVoxelOpaquePtr(),
                            payload.subVoxelOpaqueCount(),
                            false
                        );
                    }
                    if (payload.subVoxelCutoutCount() > 0) {
                        active.uploadSubVoxelQuads(
                            sectionId,
                            payload.subVoxelCutoutPtr(),
                            payload.subVoxelCutoutCount(),
                            true
                        );
                    }
                }
            } catch (RuntimeException ex) {
                LOGGER.warn(
                    "Skipping section ({}, {}, {}) upload due to pipeline capacity/state error: {}",
                    payload.secX(),
                    payload.secY(),
                    payload.secZ(),
                    ex.getMessage()
                );
            } finally {
                holder.irisOpt$clearAndClosePayload();
            }
        }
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
        if (!RendererFallbackHooks.shouldExecuteMvpRender() || matrices == null) {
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

        matrices.modelView().get(currViewScratch);
        matrices.projection().get(projScratch);

        ClientLevel level = mc.level;
        float partialTick = mc.getTimer().getGameTimeDeltaPartialTick(true);
        int currTick = level != null ? (int) level.getGameTime() : 0;
        float sunAngle = level != null ? level.getSunAngle(partialTick) : 0.35f;
        float sunDirX = (float) -Math.sin(sunAngle);
        float sunDirY = (float) Math.cos(sunAngle);
        float sunDirZ = 0.25f;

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
            1.0f,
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
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        if (width <= 0 || height <= 0 || blockAtlasTexId <= 0) {
            return;
        }
        MvpRenderPipeline active = ensurePipelineInitialized();
        if (active == null) {
            return;
        }

        if (!hasPrevFrame) {
            System.arraycopy(currView16, 0, prevViewScratch, 0, 16);
            prevCamX = camX;
            prevCamY = camY;
            prevCamZ = camZ;
            hasPrevFrame = true;
        }

        syncedMaterialCount = materialMapper.syncToRegistry(active.materialRegistry(), syncedMaterialCount);

        active.frameState().updateFromMatrices(
            camX,
            camY,
            camZ,
            prevCamX,
            prevCamY,
            prevCamZ,
            currView16,
            prevViewScratch,
            vanillaProj16
        );
        active.frameState().setLightingAndTiming(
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

        active.renderFrame(vanillaFboId, width, height, blockAtlasTexId);

        System.arraycopy(currView16, 0, prevViewScratch, 0, 16);
        prevCamX = camX;
        prevCamY = camY;
        prevCamZ = camZ;
        frameIndex++;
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
                524_288,
                524_288,
                32_768,
                16L * 1024L * 1024L,
                null,
                false
            );
            this.pipeline = new MvpRenderPipeline(width, height, cfg);
            this.syncedMaterialCount = materialMapper.syncToRegistry(this.pipeline.materialRegistry(), 0);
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

    private void resetFrameTracking() {
        hasPrevFrame = false;
        frameIndex = 0;
    }

    private void destroyPipeline() {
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
