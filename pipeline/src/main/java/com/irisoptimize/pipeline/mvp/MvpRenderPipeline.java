package com.irisoptimize.pipeline.mvp;

import com.irisoptimize.coregl.buffer.ExplicitFlushRingBuffer;
import com.irisoptimize.coregl.buffer.StagingDmaTransfer;
import com.irisoptimize.coregl.debug.GlTimestampProfiler;
import com.irisoptimize.coregl.dsa.GlBuffer;
import com.irisoptimize.coregl.dsa.GlVertexArray;
import com.irisoptimize.coregl.layout.ClusterMetaLayout;
import com.irisoptimize.coregl.layout.FrameUboLayout;
import com.irisoptimize.coregl.layout.MaterialEntryLayout;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.coregl.layout.SubVoxelQuadLayout;
import com.irisoptimize.coregl.shader.GlShaderCompiler;
import com.irisoptimize.coregl.shader.GlslPreprocessor;
import com.irisoptimize.coregl.shader.ProgramBinaryCache;
import com.irisoptimize.coregl.state.GlStateTracker;
import com.irisoptimize.coregl.state.VanillaGlStateGuard;
import com.irisoptimize.pipeline.VBufferWord;
import com.irisoptimize.pipeline.graph.RenderGraphDag;
import com.irisoptimize.pipeline.graph.RenderGraphExecutor;
import com.irisoptimize.pipeline.graph.RenderGraphPass;
import com.irisoptimize.pipeline.graph.ResourceAccess;
import com.irisoptimize.pipeline.graph.TransientResourcePool;
import com.irisoptimize.pipeline.graph.TransientResourceSpec;
import com.irisoptimize.pipeline.material.MaterialAtlasRegistry;
import com.irisoptimize.pipeline.section.CameraRelativeFrameState;
import com.irisoptimize.pipeline.section.SectionTableManager;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure Java 21 + LWJGL OpenGL 4.6 Core Phase 1 MVP Render Pipeline (SPEC §6 + §7 + M5).
 *
 * <p>Executes Pass 1 (Frame Prologue) -> Pass 3a (V-Buffer Opaque) -> Pass 3b (V-Buffer Cutout) ->
 * Pass 6a (Compute Resolve MVP) -> Composite (Reversed-Z to Vanilla depth writeback), strictly
 * wrapped inside {@link VanillaGlStateGuard} {@code try/finally} with zero per-frame heap allocations.
 */
public final class MvpRenderPipeline implements AutoCloseable {
    public static final String RES_VBUFFER = "vbuffer";
    public static final String RES_DEPTH = "depth";
    public static final String RES_VBUFFER_FBO = "vbuffer_fbo";
    public static final String RES_HDR_COLOR = "hdr_color";
    public static final String RES_VANILLA_TARGET = "vanilla_target";

    public static final String PASS_3A_OPAQUE = "pass3a_vbuffer_opaque";
    public static final String PASS_3B_CUTOUT = "pass3b_vbuffer_cutout";
    public static final String PASS_6A_RESOLVE = "pass6_visibility_resolve";
    public static final String PASS_9_COMPOSITE = "pass9_composite_to_vanilla";

    private static final int LAYER_1A_AXIS = 0;
    private static final int LAYER_1B_SUBVOXEL = 1;

    public record Config(
        int maxSections,
        int maxMaterials,
        int maxAxisQuads,
        int maxSubVoxelQuads,
        int maxClusters,
        long stagingSlotBytes,
        Path shaderCacheDir,
        boolean enableFp16
    ) {
        public static Config defaults() {
            return new Config(
                SectionTableManager.DEFAULT_MAX_SECTIONS,
                MaterialAtlasRegistry.DEFAULT_CAPACITY,
                65_536,
                65_536,
                16_384,
                8L * 1024L * 1024L,
                null,
                false
            );
        }
    }

    private final Config config;
    private final GlStateTracker tracker = new GlStateTracker();
    private final VanillaGlStateGuard stateGuard = new VanillaGlStateGuard();
    private final GlVertexArray emptyVao = new GlVertexArray();
    private final ExplicitFlushRingBuffer stagingRing;
    private final StagingDmaTransfer dmaTransfer;
    private final ExplicitFlushRingBuffer.Allocation stagingAlloc = new ExplicitFlushRingBuffer.Allocation();
    private final GlTimestampProfiler profiler;

    private final SectionTableManager sectionTable;
    private final MaterialAtlasRegistry materialRegistry;
    private final CameraRelativeFrameState frameState = new CameraRelativeFrameState();

    private final GlBuffer frameUboBuffer = new GlBuffer();
    private final GlBuffer sectionTableBuffer = new GlBuffer();
    private final GlBuffer axisQuadBuffer = new GlBuffer();
    private final GlBuffer subVoxelQuadBuffer = new GlBuffer();
    private final GlBuffer clusterMetaBuffer = new GlBuffer();
    private final GlBuffer visibleClusterBuffer = new GlBuffer();
    private final GlBuffer compactedPrimBuffer = new GlBuffer();
    private final GlBuffer materialTableBuffer = new GlBuffer();

    private final long axisQuadMirrorPtr;
    private final long subVoxelQuadMirrorPtr;
    private final long clusterMetaMirrorPtr;
    private final long visibleClusterMirrorPtr;
    private final long compactedPrimMirrorPtr;

    private final int[] clusterSectionIds;
    private final int[] clusterLayerKinds;
    private final int[] clusterPrimCounts;
    private final boolean[] clusterCutoutFlags;
    private final boolean[] clusterActiveFlags;
    private final int[] clusterVisibleIds;
    private int clusterCount;
    private int axisQuadCount;
    private int subVoxelQuadCount;

    private int dirtyAxisQuadStart = Integer.MAX_VALUE;
    private int dirtyAxisQuadEnd;
    private int dirtySubVoxelQuadStart = Integer.MAX_VALUE;
    private int dirtySubVoxelQuadEnd;
    private int dirtyClusterStart = Integer.MAX_VALUE;
    private int dirtyClusterEnd;
    private boolean compactedDirty;

    private int opaqueAxisBase;
    private int opaqueAxisCount;
    private int opaqueSubVoxelBase;
    private int opaqueSubVoxelCount;
    private int cutoutAxisBase;
    private int cutoutAxisCount;
    private int cutoutSubVoxelBase;
    private int cutoutSubVoxelCount;

    private final int vbufferOpaqueProgram;
    private final int vbufferCutoutProgram;
    private final int resolveMvpProgram;
    private final int compositeProgram;

    private final TransientResourcePool resourcePool = new TransientResourcePool();
    private final RenderGraphExecutor graphExecutor = new RenderGraphExecutor(resourcePool);
    private int graphWidth = -1;
    private int graphHeight = -1;

    // Reusable per-frame dispatch parameters (zero heap allocation)
    private int activeVanillaFboId;
    private int activeWidth;
    private int activeHeight;
    private int activeBlockAtlasTexId;

    private final IntBuffer clearUIntScratch = MemoryUtil.memAllocInt(4);
    private final FloatBuffer clearFloatScratch = MemoryUtil.memAllocFloat(4);
    private boolean closed;

    public MvpRenderPipeline(int initialWidth, int initialHeight) throws IOException {
        this(initialWidth, initialHeight, Config.defaults());
    }

    public MvpRenderPipeline(int initialWidth, int initialHeight, Config config) throws IOException {
        this.config = Objects.requireNonNull(config, "config");
        if (initialWidth <= 0 || initialHeight <= 0) {
            throw new IllegalArgumentException("Dimensions must be > 0, got " + initialWidth + "x" + initialHeight);
        }

        this.stagingRing = new ExplicitFlushRingBuffer(config.stagingSlotBytes());
        this.dmaTransfer = new StagingDmaTransfer(this.stagingRing);
        this.profiler = new GlTimestampProfiler();

        this.sectionTable = new SectionTableManager(
            config.maxSections(),
            SectionTableManager.DEFAULT_GRID_SIZE_XZ,
            SectionTableManager.DEFAULT_GRID_SIZE_Y,
            SectionTableManager.DEFAULT_GRID_SIZE_XZ
        );
        this.materialRegistry = new MaterialAtlasRegistry(config.maxMaterials());

        int maxCompactedPrims = Math.multiplyExact(config.maxClusters(), VBufferWord.MAX_LOCAL_PRIMS);

        this.frameUboBuffer.allocateImmutable(FrameUboLayout.SIZE_BYTES, 0);
        this.sectionTableBuffer.allocateImmutable(sectionTable.sectionInfoBufferBytes(), 0);
        this.axisQuadBuffer.allocateImmutable((long) config.maxAxisQuads() * PackedAxisQuadLayout.SIZE_BYTES, 0);
        this.subVoxelQuadBuffer.allocateImmutable((long) config.maxSubVoxelQuads() * SubVoxelQuadLayout.SIZE_BYTES, 0);
        this.clusterMetaBuffer.allocateImmutable((long) config.maxClusters() * ClusterMetaLayout.SIZE_BYTES, 0);
        this.visibleClusterBuffer.allocateImmutable((long) config.maxClusters() * 4L, 0);
        this.compactedPrimBuffer.allocateImmutable((long) maxCompactedPrims * 4L, 0);
        this.materialTableBuffer.allocateImmutable(materialRegistry.bufferBytes(), 0);

        this.axisQuadMirrorPtr = MemoryUtil.nmemCalloc(config.maxAxisQuads(), PackedAxisQuadLayout.SIZE_BYTES);
        this.subVoxelQuadMirrorPtr = MemoryUtil.nmemCalloc(config.maxSubVoxelQuads(), SubVoxelQuadLayout.SIZE_BYTES);
        this.clusterMetaMirrorPtr = MemoryUtil.nmemCalloc(config.maxClusters(), ClusterMetaLayout.SIZE_BYTES);
        this.visibleClusterMirrorPtr = MemoryUtil.nmemCalloc(config.maxClusters(), 4L);
        this.compactedPrimMirrorPtr = MemoryUtil.nmemCalloc(maxCompactedPrims, 4L);

        this.clusterSectionIds = new int[config.maxClusters()];
        this.clusterLayerKinds = new int[config.maxClusters()];
        this.clusterPrimCounts = new int[config.maxClusters()];
        this.clusterCutoutFlags = new boolean[config.maxClusters()];
        this.clusterActiveFlags = new boolean[config.maxClusters()];
        this.clusterVisibleIds = new int[config.maxClusters()];

        clearUIntScratch.put(0, 0).put(1, 0).put(2, 0).put(3, 0);
        clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);

        GlShaderCompiler compiler = new GlShaderCompiler(createClasspathPreprocessor());
        ProgramBinaryCache cache = config.shaderCacheDir() != null ? new ProgramBinaryCache(config.shaderCacheDir()) : null;

        this.vbufferOpaqueProgram = compileGraphicsShader(
            compiler,
            cache,
            "shaders/vbuffer/vbuffer_opaque.vert",
            "shaders/vbuffer/vbuffer_opaque.frag",
            false
        );
        this.vbufferCutoutProgram = compileGraphicsShader(
            compiler,
            cache,
            "shaders/vbuffer/vbuffer_cutout.vert",
            "shaders/vbuffer/vbuffer_cutout.frag",
            false
        );
        this.resolveMvpProgram = compileComputeShader(
            compiler,
            cache,
            "shaders/resolve/resolve_mvp.comp",
            config.enableFp16()
        );
        this.compositeProgram = compileGraphicsShader(
            compiler,
            cache,
            "shaders/composite/composite_to_vanilla.vert",
            "shaders/composite/composite_to_vanilla.frag",
            false
        );

        rebuildGraphForResolution(initialWidth, initialHeight);
    }

    /**
     * Appends Layer 1a {@code PackedAxisQuad} primitives for {@code sectionId} from off-heap memory.
     */
    public void uploadAxisQuads(int sectionId, long quadsPtr, int quadCount, boolean cutout) {
        ensureOpen();
        if (quadCount <= 0) {
            return;
        }
        if (quadsPtr == 0L) {
            throw new IllegalArgumentException("quadsPtr must be non-null");
        }
        if (!sectionTable.isSectionLoaded(sectionId)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not loaded");
        }
        if (axisQuadCount + quadCount > config.maxAxisQuads()) {
            throw new IllegalStateException("AxisQuadBuffer capacity exceeded");
        }

        int baseQuadOffset = axisQuadCount;
        long byteOffset = (long) baseQuadOffset * PackedAxisQuadLayout.SIZE_BYTES;
        long byteLength = (long) quadCount * PackedAxisQuadLayout.SIZE_BYTES;
        MemoryUtil.memCopy(quadsPtr, axisQuadMirrorPtr + byteOffset, byteLength);
        axisQuadCount += quadCount;
        dirtyAxisQuadStart = Math.min(dirtyAxisQuadStart, baseQuadOffset);
        dirtyAxisQuadEnd = Math.max(dirtyAxisQuadEnd, axisQuadCount);

        appendClusters(sectionId, LAYER_1A_AXIS, baseQuadOffset, quadCount, cutout);
    }

    /**
     * Appends Layer 1b {@code SubVoxelQuad} primitives for {@code sectionId} from off-heap memory.
     */
    public void uploadSubVoxelQuads(int sectionId, long quadsPtr, int quadCount, boolean cutout) {
        ensureOpen();
        if (quadCount <= 0) {
            return;
        }
        if (quadsPtr == 0L) {
            throw new IllegalArgumentException("quadsPtr must be non-null");
        }
        if (!sectionTable.isSectionLoaded(sectionId)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not loaded");
        }
        if (subVoxelQuadCount + quadCount > config.maxSubVoxelQuads()) {
            throw new IllegalStateException("SubVoxelQuadBuffer capacity exceeded");
        }

        int baseQuadOffset = subVoxelQuadCount;
        long byteOffset = (long) baseQuadOffset * SubVoxelQuadLayout.SIZE_BYTES;
        long byteLength = (long) quadCount * SubVoxelQuadLayout.SIZE_BYTES;
        MemoryUtil.memCopy(quadsPtr, subVoxelQuadMirrorPtr + byteOffset, byteLength);
        subVoxelQuadCount += quadCount;
        dirtySubVoxelQuadStart = Math.min(dirtySubVoxelQuadStart, baseQuadOffset);
        dirtySubVoxelQuadEnd = Math.max(dirtySubVoxelQuadEnd, subVoxelQuadCount);

        appendClusters(sectionId, LAYER_1B_SUBVOXEL, baseQuadOffset, quadCount, cutout);
    }

    /**
     * Deactivates all uploaded clusters belonging to {@code sectionId} and marks the compacted draw list dirty.
     */
    public void removeSectionGeometry(int sectionId) {
        ensureOpen();
        boolean changed = false;
        for (int i = 0; i < clusterCount; i++) {
            if (clusterActiveFlags[i] && clusterSectionIds[i] == sectionId) {
                clusterActiveFlags[i] = false;
                changed = true;
            }
        }
        if (changed) {
            compactedDirty = true;
        }
    }

    /**
     * Renders one complete frame using {@link #frameState()} and composites Reversed-Z color/depth
     * onto {@code vanillaFboId}. All GL state mutations are guarded by {@link VanillaGlStateGuard}.
     */
    public void renderFrame(int vanillaFboId, int width, int height, int blockAtlasTexId) {
        renderFrame(vanillaFboId, width, height, blockAtlasTexId, this.frameState);
    }

    public void renderFrame(
        int vanillaFboId,
        int width,
        int height,
        int blockAtlasTexId,
        CameraRelativeFrameState externalFrameState
    ) {
        ensureOpen();
        Objects.requireNonNull(externalFrameState, "frameState");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Render dimensions must be > 0, got " + width + "x" + height);
        }
        if (width != graphWidth || height != graphHeight) {
            rebuildGraphForResolution(width, height);
        }

        this.activeVanillaFboId = vanillaFboId;
        this.activeWidth = width;
        this.activeHeight = height;
        this.activeBlockAtlasTexId = blockAtlasTexId;

        profiler.beginFrame();
        stagingRing.beginFrame();

        // Pass 1 (Frame Prologue): FrameUBO + dirty SectionTable / MaterialTable / static geometry DMA
        stagingRing.allocate(FrameUboLayout.SIZE_BYTES, FrameUboLayout.ALIGNMENT, stagingAlloc);
        externalFrameState.writeToFrameUbo(stagingAlloc.writePtr);
        dmaTransfer.queueCopy(stagingAlloc.bufferOffset, frameUboBuffer, 0L, FrameUboLayout.SIZE_BYTES);

        sectionTable.queueDirtyUploads(stagingRing, dmaTransfer, sectionTableBuffer);
        materialRegistry.queueDirtyUploads(stagingRing, dmaTransfer, materialTableBuffer);
        queueDirtyGeometryUploads();

        int copiedCount = dmaTransfer.executePrologueCopies();
        if (copiedCount > 0) {
            GL42C.glMemoryBarrier(GL42C.GL_UNIFORM_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        }

        stateGuard.capture(tracker);
        try {
            tracker.bindUboBase(0, frameUboBuffer.id());
            graphExecutor.executeFrame(profiler);
        } finally {
            stateGuard.restore(tracker);
        }

        stagingRing.endFrame();
        profiler.endFrame();
    }

    private void executePass3aOpaque(RenderGraphExecutor.PassContext ctx) {
        int vbufFbo = ctx.resourceHandle(RES_VBUFFER_FBO);
        tracker.bindFramebuffer(vbufFbo);
        GL11C.glViewport(0, 0, activeWidth, activeHeight);
        GL11C.glColorMask(true, true, true, true);
        tracker.setBlend(false);
        tracker.setDepthTest(true);
        tracker.setDepthMask(true);
        tracker.setDepthFunc(GL11C.GL_GEQUAL);
        tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
        tracker.setCullFace(true);
        GL11C.glCullFace(GL11C.GL_BACK);
        GL11C.glFrontFace(GL11C.GL_CCW);

        clearUIntScratch.position(0).limit(4);
        clearFloatScratch.position(0).limit(1);
        GL45C.glClearNamedFramebufferuiv(vbufFbo, GL11C.GL_COLOR, 0, clearUIntScratch);
        GL45C.glClearNamedFramebufferfv(vbufFbo, GL11C.GL_DEPTH, 0, clearFloatScratch);

        if (opaqueAxisCount == 0 && opaqueSubVoxelCount == 0) {
            return;
        }

        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(vbufferOpaqueProgram);
        tracker.bindSsboBase(0, sectionTableBuffer.id());
        tracker.bindSsboBase(1, visibleClusterBuffer.id());
        tracker.bindSsboBase(2, compactedPrimBuffer.id());
        tracker.bindSsboBase(3, axisQuadBuffer.id());
        tracker.bindSsboBase(4, subVoxelQuadBuffer.id());
        tracker.bindSsboBase(5, clusterMetaBuffer.id());

        if (opaqueAxisCount > 0) {
            GL41C.glProgramUniform1ui(vbufferOpaqueProgram, 0, opaqueAxisBase);
            GL41C.glProgramUniform1ui(vbufferOpaqueProgram, 1, LAYER_1A_AXIS);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, opaqueAxisCount * 6);
        }
        if (opaqueSubVoxelCount > 0) {
            GL41C.glProgramUniform1ui(vbufferOpaqueProgram, 0, opaqueSubVoxelBase);
            GL41C.glProgramUniform1ui(vbufferOpaqueProgram, 1, LAYER_1B_SUBVOXEL);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, opaqueSubVoxelCount * 6);
        }
    }

    private void executePass3bCutout(RenderGraphExecutor.PassContext ctx) {
        if (cutoutAxisCount == 0 && cutoutSubVoxelCount == 0) {
            return;
        }

        int vbufFbo = ctx.resourceHandle(RES_VBUFFER_FBO);
        tracker.bindFramebuffer(vbufFbo);
        GL11C.glViewport(0, 0, activeWidth, activeHeight);
        GL11C.glColorMask(true, true, true, true);
        tracker.setBlend(false);
        tracker.setDepthTest(true);
        tracker.setDepthMask(true);
        tracker.setDepthFunc(GL11C.GL_GEQUAL);
        tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
        tracker.setCullFace(false);

        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(vbufferCutoutProgram);
        tracker.bindTextureUnit(0, activeBlockAtlasTexId);
        tracker.bindSsboBase(0, sectionTableBuffer.id());
        tracker.bindSsboBase(1, visibleClusterBuffer.id());
        tracker.bindSsboBase(2, compactedPrimBuffer.id());
        tracker.bindSsboBase(3, axisQuadBuffer.id());
        tracker.bindSsboBase(4, subVoxelQuadBuffer.id());
        tracker.bindSsboBase(5, clusterMetaBuffer.id());
        tracker.bindSsboBase(6, materialTableBuffer.id());

        if (cutoutAxisCount > 0) {
            GL41C.glProgramUniform1ui(vbufferCutoutProgram, 0, cutoutAxisBase);
            GL41C.glProgramUniform1ui(vbufferCutoutProgram, 1, LAYER_1A_AXIS);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, cutoutAxisCount * 6);
        }
        if (cutoutSubVoxelCount > 0) {
            GL41C.glProgramUniform1ui(vbufferCutoutProgram, 0, cutoutSubVoxelBase);
            GL41C.glProgramUniform1ui(vbufferCutoutProgram, 1, LAYER_1B_SUBVOXEL);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, cutoutSubVoxelCount * 6);
        }
    }

    private void executePass6aResolve(RenderGraphExecutor.PassContext ctx) {
        int vbufTex = ctx.resourceHandle(RES_VBUFFER);
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);

        tracker.useProgram(resolveMvpProgram);
        tracker.bindTextureUnit(0, activeBlockAtlasTexId);
        tracker.bindTextureUnit(1, vbufTex);
        tracker.bindTextureUnit(2, depthTex);
        tracker.bindImageTexture(3, hdrTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);

        tracker.bindSsboBase(0, sectionTableBuffer.id());
        tracker.bindSsboBase(1, visibleClusterBuffer.id());
        tracker.bindSsboBase(2, clusterMetaBuffer.id());
        tracker.bindSsboBase(3, axisQuadBuffer.id());
        tracker.bindSsboBase(4, subVoxelQuadBuffer.id());
        tracker.bindSsboBase(5, materialTableBuffer.id());

        int groupsX = (activeWidth + 7) >>> 3;
        int groupsY = (activeHeight + 7) >>> 3;
        GL43C.glDispatchCompute(groupsX, groupsY, 1);
    }

    private void executePass9Composite(RenderGraphExecutor.PassContext ctx) {
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);
        int depthTex = ctx.resourceHandle(RES_DEPTH);

        tracker.bindFramebuffer(activeVanillaFboId);
        GL11C.glViewport(0, 0, activeWidth, activeHeight);
        GL11C.glColorMask(true, true, true, true);
        tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
        tracker.setDepthTest(true);
        tracker.setDepthMask(true);
        tracker.setDepthFunc(GL11C.GL_LEQUAL);
        tracker.setCullFace(false);
        tracker.setBlend(false);

        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(compositeProgram);
        tracker.bindTextureUnit(0, hdrTex);
        tracker.bindTextureUnit(1, depthTex);

        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
    }

    private void appendClusters(int sectionId, int layerKind, int baseQuadOffset, int quadCount, boolean cutout) {
        int remaining = quadCount;
        int cursor = baseQuadOffset;
        while (remaining > 0) {
            int slice = Math.min(remaining, VBufferWord.MAX_LOCAL_PRIMS);
            if (clusterCount >= config.maxClusters()) {
                throw new IllegalStateException("ClusterMeta capacity exceeded: " + config.maxClusters());
            }
            int clusterIdx = clusterCount++;
            int visIdx = clusterIdx; // Direct 1:1 visible mapping for Phase 1 MVP before Pass 2 culling

            long metaAddr = clusterMetaMirrorPtr + (long) clusterIdx * ClusterMetaLayout.SIZE_BYTES;
            int layerAndFlags = ClusterMetaLayout.packLayerAndFlags(layerKind, 0, slice, cutout ? 1 : 0);
            int extentPack = ClusterMetaLayout.packAabbExtent(16.0f, 16.0f, 16.0f);
            ClusterMetaLayout.write(metaAddr, layerAndFlags, cursor, sectionId, 0, 0.0f, 0.0f, 0.0f, extentPack);

            MemoryUtil.memPutInt(visibleClusterMirrorPtr + (long) visIdx * 4L, clusterIdx);

            clusterSectionIds[clusterIdx] = sectionId;
            clusterLayerKinds[clusterIdx] = layerKind;
            clusterPrimCounts[clusterIdx] = slice;
            clusterCutoutFlags[clusterIdx] = cutout;
            clusterActiveFlags[clusterIdx] = true;
            clusterVisibleIds[clusterIdx] = visIdx;

            dirtyClusterStart = Math.min(dirtyClusterStart, clusterIdx);
            dirtyClusterEnd = Math.max(dirtyClusterEnd, clusterIdx + 1);

            cursor += slice;
            remaining -= slice;
        }
        compactedDirty = true;
    }

    private void queueDirtyGeometryUploads() {
        if (dirtyAxisQuadEnd > dirtyAxisQuadStart) {
            long offset = (long) dirtyAxisQuadStart * PackedAxisQuadLayout.SIZE_BYTES;
            long len = (long) (dirtyAxisQuadEnd - dirtyAxisQuadStart) * PackedAxisQuadLayout.SIZE_BYTES;
            stageAndQueue(axisQuadMirrorPtr + offset, axisQuadBuffer, offset, len, PackedAxisQuadLayout.ALIGNMENT);
            dirtyAxisQuadStart = Integer.MAX_VALUE;
            dirtyAxisQuadEnd = 0;
        } else {
            dirtyAxisQuadStart = Integer.MAX_VALUE;
            dirtyAxisQuadEnd = 0;
        }

        if (dirtySubVoxelQuadEnd > dirtySubVoxelQuadStart) {
            long offset = (long) dirtySubVoxelQuadStart * SubVoxelQuadLayout.SIZE_BYTES;
            long len = (long) (dirtySubVoxelQuadEnd - dirtySubVoxelQuadStart) * SubVoxelQuadLayout.SIZE_BYTES;
            stageAndQueue(subVoxelQuadMirrorPtr + offset, subVoxelQuadBuffer, offset, len, SubVoxelQuadLayout.ALIGNMENT);
            dirtySubVoxelQuadStart = Integer.MAX_VALUE;
            dirtySubVoxelQuadEnd = 0;
        } else {
            dirtySubVoxelQuadStart = Integer.MAX_VALUE;
            dirtySubVoxelQuadEnd = 0;
        }

        if (dirtyClusterEnd > dirtyClusterStart) {
            long metaOffset = (long) dirtyClusterStart * ClusterMetaLayout.SIZE_BYTES;
            long metaLen = (long) (dirtyClusterEnd - dirtyClusterStart) * ClusterMetaLayout.SIZE_BYTES;
            stageAndQueue(clusterMetaMirrorPtr + metaOffset, clusterMetaBuffer, metaOffset, metaLen, ClusterMetaLayout.ALIGNMENT);

            long visOffset = (long) dirtyClusterStart * 4L;
            long visLen = (long) (dirtyClusterEnd - dirtyClusterStart) * 4L;
            stageAndQueue(visibleClusterMirrorPtr + visOffset, visibleClusterBuffer, visOffset, visLen, 4);

            dirtyClusterStart = Integer.MAX_VALUE;
            dirtyClusterEnd = 0;
        } else {
            dirtyClusterStart = Integer.MAX_VALUE;
            dirtyClusterEnd = 0;
        }

        if (compactedDirty) {
            int totalPrims = rebuildCompactedPrimMirror();
            if (totalPrims > 0) {
                stageAndQueue(compactedPrimMirrorPtr, compactedPrimBuffer, 0L, (long) totalPrims * 4L, 4);
            }
            compactedDirty = false;
        }
    }

    private int rebuildCompactedPrimMirror() {
        int cursor = 0;
        opaqueAxisBase = cursor;
        cursor = appendCompactedBucket(cursor, LAYER_1A_AXIS, false);
        opaqueAxisCount = cursor - opaqueAxisBase;

        opaqueSubVoxelBase = cursor;
        cursor = appendCompactedBucket(cursor, LAYER_1B_SUBVOXEL, false);
        opaqueSubVoxelCount = cursor - opaqueSubVoxelBase;

        cutoutAxisBase = cursor;
        cursor = appendCompactedBucket(cursor, LAYER_1A_AXIS, true);
        cutoutAxisCount = cursor - cutoutAxisBase;

        cutoutSubVoxelBase = cursor;
        cursor = appendCompactedBucket(cursor, LAYER_1B_SUBVOXEL, true);
        cutoutSubVoxelCount = cursor - cutoutSubVoxelBase;

        return cursor;
    }

    private int appendCompactedBucket(int cursor, int targetLayerKind, boolean targetCutout) {
        for (int i = 0; i < clusterCount; i++) {
            if (!clusterActiveFlags[i]
                || clusterLayerKinds[i] != targetLayerKind
                || clusterCutoutFlags[i] != targetCutout) {
                continue;
            }
            int visId = clusterVisibleIds[i];
            int count = clusterPrimCounts[i];
            for (int p = 0; p < count; p++) {
                int word = VBufferWord.pack(visId, p, targetCutout);
                MemoryUtil.memPutInt(compactedPrimMirrorPtr + (long) cursor * 4L, word);
                cursor++;
            }
        }
        return cursor;
    }

    private void stageAndQueue(long srcPtr, GlBuffer dstBuffer, long dstOffset, long byteLength, int align) {
        if (byteLength <= 0L) {
            return;
        }
        if (byteLength > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("DMA upload too large: " + byteLength);
        }
        stagingRing.allocate((int) byteLength, align, stagingAlloc);
        MemoryUtil.memCopy(srcPtr, stagingAlloc.writePtr, byteLength);
        dmaTransfer.queueCopy(stagingAlloc.bufferOffset, dstBuffer, dstOffset, byteLength);
    }

    private void rebuildGraphForResolution(int width, int height) {
        graphWidth = width;
        graphHeight = height;

        graphExecutor.declareResource(TransientResourceSpec.texture2D(RES_VBUFFER, width, height, GL30C.GL_R32UI));
        graphExecutor.declareResource(
            TransientResourceSpec.texture2D(RES_DEPTH, width, height, GL30C.GL_DEPTH_COMPONENT32F)
        );
        graphExecutor.declareResource(
            TransientResourceSpec.fbo(
                RES_VBUFFER_FBO,
                width,
                height,
                List.of(
                    new TransientResourceSpec.AttachmentSpec(GL30C.GL_COLOR_ATTACHMENT0, RES_VBUFFER),
                    new TransientResourceSpec.AttachmentSpec(GL30C.GL_DEPTH_ATTACHMENT, RES_DEPTH)
                )
            )
        );
        graphExecutor.declareResource(
            TransientResourceSpec.texture2D(RES_HDR_COLOR, width, height, GL30C.GL_R11F_G11F_B10F)
        );

        RenderGraphDag dag = new RenderGraphDag()
            .addPass(new RenderGraphPass(PASS_3A_OPAQUE, Set.of(), Set.of(RES_VBUFFER, RES_DEPTH, RES_VBUFFER_FBO), false, 6, 0))
            .addPass(new RenderGraphPass(PASS_3B_CUTOUT, Set.of(), Set.of(RES_VBUFFER, RES_DEPTH, RES_VBUFFER_FBO), false, 7, 0))
            .addPass(new RenderGraphPass(PASS_6A_RESOLVE, Set.of(RES_VBUFFER, RES_DEPTH), Set.of(RES_HDR_COLOR), false, 6, 4))
            .addPass(new RenderGraphPass(PASS_9_COMPOSITE, Set.of(RES_HDR_COLOR, RES_DEPTH), Set.of(RES_VANILLA_TARGET), true, 0, 0));

        graphExecutor.registerPass(
            PASS_3A_OPAQUE,
            List.of(
                ResourceAccess.write(RES_VBUFFER, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                ResourceAccess.write(RES_VBUFFER_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
            ),
            this::executePass3aOpaque
        );
        graphExecutor.registerPass(
            PASS_3B_CUTOUT,
            List.of(
                ResourceAccess.write(RES_VBUFFER, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                ResourceAccess.write(RES_VBUFFER_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
            ),
            this::executePass3bCutout
        );
        graphExecutor.registerPass(
            PASS_6A_RESOLVE,
            List.of(
                ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
            ),
            this::executePass6aResolve
        );
        graphExecutor.registerPass(
            PASS_9_COMPOSITE,
            List.of(
                ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH)
            ),
            this::executePass9Composite
        );

        graphExecutor.compile(dag, Set.of(RES_VANILLA_TARGET));
    }

    public SectionTableManager sectionTable() {
        return sectionTable;
    }

    public MaterialAtlasRegistry materialRegistry() {
        return materialRegistry;
    }

    public CameraRelativeFrameState frameState() {
        return frameState;
    }

    public GlTimestampProfiler profiler() {
        return profiler;
    }

    public RenderGraphExecutor graphExecutor() {
        return graphExecutor;
    }

    public TransientResourcePool resourcePool() {
        return resourcePool;
    }

    public int opaqueAxisQuadCount() {
        return opaqueAxisCount;
    }

    public int opaqueSubVoxelQuadCount() {
        return opaqueSubVoxelCount;
    }

    public int cutoutAxisQuadCount() {
        return cutoutAxisCount;
    }

    public int cutoutSubVoxelQuadCount() {
        return cutoutSubVoxelCount;
    }

    private static GlslPreprocessor createClasspathPreprocessor() {
        ClassLoader cl = MvpRenderPipeline.class.getClassLoader();
        return new GlslPreprocessor((currentFile, includePath) -> {
            String normalized = includePath.replace('\\', '/');
            String resourcePath = normalized.startsWith("shaders/") ? normalized : "shaders/" + normalized;
            String content = readClasspathResource(cl, resourcePath);
            if (content == null && currentFile != null) {
                int slash = currentFile.lastIndexOf('/');
                if (slash >= 0) {
                    String rel = currentFile.substring(0, slash + 1) + normalized;
                    content = readClasspathResource(cl, rel);
                    if (content != null) {
                        resourcePath = rel;
                    }
                }
            }
            return content != null ? new GlslPreprocessor.ResolvedInclude(resourcePath, content) : null;
        });
    }

    private static String readClasspathResource(ClassLoader cl, String path) throws IOException {
        try (InputStream in = cl.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int compileGraphicsShader(
        GlShaderCompiler compiler,
        ProgramBinaryCache cache,
        String vertPath,
        String fragPath,
        boolean requestFp16
    ) throws IOException {
        ClassLoader cl = MvpRenderPipeline.class.getClassLoader();
        String vertSrc = readRequiredResource(cl, vertPath);
        String fragSrc = readRequiredResource(cl, fragPath);
        if (cache != null) {
            return compiler.compileGraphicsCached(
                cache,
                vertPath,
                vertSrc,
                fragPath,
                fragSrc,
                Collections.emptyMap(),
                requestFp16
            );
        }
        return compiler.compileGraphics(vertPath, vertSrc, fragPath, fragSrc, Collections.emptyMap(), requestFp16);
    }

    private static int compileComputeShader(
        GlShaderCompiler compiler,
        ProgramBinaryCache cache,
        String compPath,
        boolean requestFp16
    ) throws IOException {
        ClassLoader cl = MvpRenderPipeline.class.getClassLoader();
        String compSrc = readRequiredResource(cl, compPath);
        if (cache != null) {
            return compiler.compileComputeCached(
                cache,
                compPath,
                compSrc,
                Collections.emptyMap(),
                requestFp16
            );
        }
        return compiler.compileCompute(compPath, compSrc, Collections.emptyMap(), requestFp16);
    }

    private static String readRequiredResource(ClassLoader cl, String path) throws IOException {
        String text = readClasspathResource(cl, path);
        if (text == null) {
            throw new IOException("Missing shader resource on classpath: " + path);
        }
        return text;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("MvpRenderPipeline is already closed");
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            GL20C.glDeleteProgram(vbufferOpaqueProgram);
            GL20C.glDeleteProgram(vbufferCutoutProgram);
            GL20C.glDeleteProgram(resolveMvpProgram);
            GL20C.glDeleteProgram(compositeProgram);

            resourcePool.close();
            profiler.close();
            emptyVao.close();
            stagingRing.close();

            frameUboBuffer.close();
            sectionTableBuffer.close();
            axisQuadBuffer.close();
            subVoxelQuadBuffer.close();
            clusterMetaBuffer.close();
            visibleClusterBuffer.close();
            compactedPrimBuffer.close();
            materialTableBuffer.close();

            sectionTable.close();
            materialRegistry.close();

            MemoryUtil.nmemFree(axisQuadMirrorPtr);
            MemoryUtil.nmemFree(subVoxelQuadMirrorPtr);
            MemoryUtil.nmemFree(clusterMetaMirrorPtr);
            MemoryUtil.nmemFree(visibleClusterMirrorPtr);
            MemoryUtil.nmemFree(compactedPrimMirrorPtr);
            MemoryUtil.memFree(clearUIntScratch);
            MemoryUtil.memFree(clearFloatScratch);
        }
    }
}
