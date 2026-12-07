package org.sakus.europium.pipeline.mvp;

import org.sakus.europium.coregl.GlOptionalCapabilities;
import org.sakus.europium.coregl.alloc.GpuFreeListAllocator;
import org.sakus.europium.coregl.alloc.RangeFreeListAllocator;
import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.buffer.WorkerStagingPool;
import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.sakus.europium.coregl.debug.GlTimestampProfiler;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.dsa.GlFramebuffer;
import org.sakus.europium.coregl.dsa.GlSampler;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.sakus.europium.coregl.dsa.GlTexture3D;
import org.sakus.europium.coregl.dsa.GlVertexArray;
import org.sakus.europium.coregl.layout.ClusterMetaLayout;
import org.sakus.europium.coregl.layout.EnvironmentUboLayout;
import org.sakus.europium.coregl.layout.FrameUboLayout;
import org.sakus.europium.coregl.layout.MaterialEntryLayout;
import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.coregl.layout.SubVoxelQuadLayout;
import org.sakus.europium.coregl.layout.VoxelSectionMaskLayout;
import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.sakus.europium.coregl.shader.ProgramBinaryCache;
import org.sakus.europium.coregl.state.GlPixelUnpackState;
import org.sakus.europium.coregl.state.GlStateTracker;
import org.sakus.europium.coregl.state.VanillaGlStateGuard;
import org.sakus.europium.pipeline.VBufferWord;
import org.sakus.europium.pipeline.atmosphere.PhysicalAtmospherePrecomputer;
import org.sakus.europium.pipeline.clipmap.VoxelClipmapCache;
import org.sakus.europium.pipeline.compat.ModCompatHook;
import org.sakus.europium.pipeline.graph.RenderGraphDag;
import org.sakus.europium.pipeline.graph.RenderGraphExecutor;
import org.sakus.europium.pipeline.graph.RenderGraphPass;
import org.sakus.europium.pipeline.graph.ResourceAccess;
import org.sakus.europium.pipeline.graph.TransientResourcePool;
import org.sakus.europium.pipeline.graph.TransientResourceSpec;
import org.sakus.europium.pipeline.layer2.Layer2InstanceManager;
import org.sakus.europium.pipeline.layer3.BerGeometryCache;
import org.sakus.europium.pipeline.layer3.DynamicVertexRing;
import org.sakus.europium.pipeline.light.ClusteredLightManager;
import org.sakus.europium.pipeline.light.SparseLightPoolManager;
import org.sakus.europium.pipeline.material.MaterialAtlasRegistry;
import org.sakus.europium.pipeline.particles.GpuParticleSystem;
import org.sakus.europium.pipeline.post.DrsController;
import org.sakus.europium.pipeline.section.CameraRelativeFrameState;
import org.sakus.europium.pipeline.section.SectionTableManager;
import org.sakus.europium.pipeline.section.WorldEnvironmentState;
import org.sakus.europium.pipeline.shaderpack.LoadedShaderPack;
import org.sakus.europium.pipeline.shadow.ShadowCascadeState;
import org.sakus.europium.pipeline.texture.BiomeColorMapManager;
import org.sakus.europium.pipeline.texture.TextureArrayBucketManager;
import org.sakus.europium.pipeline.translucent.TranslucentPassManager;
import org.sakus.europium.pipeline.ui.DirtyGuiCache;
import org.sakus.europium.pipeline.ui.MsdfTextBatchRenderer;
import org.sakus.europium.pipeline.voxel.VoxelMaskManager;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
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
    public static final long MAX_SSBO_BYTES = 128L * 1024L * 1024L;

    public interface ResizeListener {
        void onBufferResized(String bufferName, long oldBytes, long newBytes);
    }

    @FunctionalInterface
    public interface SectionVisibilityPredicate {
        boolean isSectionVisible(int secX, int secY, int secZ);
    }

    public static final String RES_VBUFFER = "vbuffer";
    public static final String RES_DEPTH = "depth";
    public static final String RES_VBUFFER_FBO = "vbuffer_fbo";
    public static final String RES_HDR_COLOR = "hdr_color";
    public static final String RES_VANILLA_TARGET = "vanilla_target";
    public static final String RES_VISIBLE_CLUSTERS = "visible_clusters";
    public static final String RES_DISOCCLUDED_CANDS = "disoccluded_candidates";
    public static final String RES_WORK_QUEUE = "work_queue";
    public static final String RES_COMPACTED_PRIMS = "compacted_prims";
    public static final String RES_DRAW_INDIRECT = "draw_indirect";
    public static final String RES_INDIRECT_COUNT = "indirect_count";
    public static final String RES_CURR_HIZ = "curr_hiz";
    public static final String RES_TILE_LISTS = "tile_lists";
    public static final String RES_MOTION_VEC = "motion_vec";
    public static final String RES_OCT_NORMAL = "oct_normal";
    public static final String RES_VRS_MASK = "vrs_mask";
    public static final String RES_SHADOW_MAP_READY = "shadow_map_ready";
    public static final String RES_SHADOW_AO = "shadow_ao";
    public static final String RES_LIGHT_CLUSTERS = "light_clusters";
    public static final String RES_HDR_SNAPSHOT = "hdr_snapshot";
    public static final String RES_OIT_ACCUM = "oit_accum";
    public static final String RES_OIT_REVEAL = "oit_reveal";
    public static final String RES_HDR_FBO = "hdr_fbo";
    public static final String RES_OIT_FBO = "oit_fbo";

    public static final String PASS_2A_CULL = "pass2a_cull";
    public static final String PASS_2A_COMPACT = "pass2a_compact";
    public static final String PASS_2_CULL = PASS_2A_CULL;
    public static final String PASS_3A_OPAQUE = "pass3a_vbuffer_opaque";
    public static final String SUB_P3A_2 = "sub_p3a_2";
    public static final String PASS_3A_OPAQUE_2B = SUB_P3A_2;
    public static final String PASS_2B_HIZ = "pass2b_hiz";
    public static final String PASS_2B_CULL = "pass2b_cull";
    public static final String PASS_2B_COMPACT = "pass2b_compact";
    public static final String PASS_3B_CUTOUT = "pass3b_vbuffer_cutout";
    public static final String PASS_END_HIZ = "pass_end_hiz";
    public static final String PASS_4A_MOTION_VRS = "pass4a_motion_vrs";
    public static final String PASS_4_TILE_CLASSIFY = "pass4_tile_classify";
    public static final String PASS_5A_LIGHT_CULL = "pass5a_clustered_light_cull";
    public static final String PASS_5B_SHADOW_MAP = "pass5b_shadow_map";
    public static final String PASS_5A_HYBRID_SHADOW = "pass5a_hybrid_shadow";
    public static final String PASS_5C_LUMEN_GI = "pass5c_lumen_gi";
    public static final String PASS_6A_RESOLVE = "pass6_visibility_resolve";
    public static final String PASS_6C_LIGHT_APPLY = "pass6c_clustered_light_apply";
    public static final String PASS_7_PHASE5_ATMOS_CLIPMAP = "pass7_atmosphere_and_clipmap";
    public static final String PASS_8_FORWARD_PHASE4 = "pass8_forward_phase4";
    public static final String PASS_8B_LUMEN_FROXEL = "pass8b_lumen_froxel";
    public static final String PASS_9A_PHASE5_TAAU_BLOOM = "pass9a_taau_bloom";
    public static final String PASS_9_COMPOSITE = "pass9_composite_to_vanilla";
    public static final int DEFAULT_SHADOW_MAP_RES = 1024;
    private static final int SHADOW_UBO_BYTES = 80;
    private static final int FROXEL_WIDTH = 160;
    private static final int FROXEL_HEIGHT = 90;
    private static final int FROXEL_DEPTH = 64;
    private static final int BLOOM_MIP_COUNT = 5;
    private static final long LUMEN_EXPOSURE_BUFFER_BYTES = 1040L;

    public static final String SUB_UPLOAD_DEFRAG = "sub_upload_defrag";
    public static final String SUB_PREP_1 = "sub_prep_1";
    public static final String SUB_COMPACT_1 = "sub_compact_1";
    public static final String SUB_FIN_1 = "sub_fin_1";
    public static final String SUB_PREP_2 = "sub_prep_2";
    public static final String SUB_COMPACT_2 = "sub_compact_2";
    public static final String SUB_FIN_2 = "sub_fin_2";
    public static final String SUB_P3B_1 = "sub_p3b_1";
    public static final String SUB_P3B_2 = "sub_p3b_2";
    public static final String SUB_RES_CLEAR = "sub_res_clear";
    public static final String SUB_RES_6A = "sub_res_6a";
    public static final String SUB_RES_6B = "sub_res_6b";
    public static final String SUB_P8_L2 = "sub_p8_l2";

    private static final int COUNTER_READBACK_SLOTS = 3;
    private static final int COUNTER_READBACK_UINTS = 32;
    private static final long COUNTER_READBACK_BYTES = COUNTER_READBACK_UINTS * 4L;

    public static final int LAYER_1A_AXIS = 0;
    public static final int LAYER_1B_SUBVOXEL = 1;
    public static final float DEFAULT_LEAF_SOLIDIFY_DISTANCE = 16.0f;
    static final int INDIRECT_COMMAND_COUNT = 112;
    static final int CMD_INDEX_OPAQUE_2A_BASE = 48;
    static final int CMD_INDEX_CUTOUT_1A_2A_BASE = 64;
    static final int CMD_INDEX_CUTOUT_1B_2A_BASE = 68;
    static final int CMD_INDEX_OPAQUE_2B_BASE = 72;
    static final int CMD_INDEX_CUTOUT_1A_2B_BASE = 88;
    static final int CMD_INDEX_CUTOUT_1B_2B_BASE = 92;
    static final int CMD_INDEX_END_HIZ_SPD_BASE = 99;
    static final int CMD_INDEX_PASS2B_HIZ_COPY = 103;
    static final int CMD_INDEX_PASS2B_HIZ_SPD_BASE = 104;
    private static final long INDIRECT_COMMAND_BUFFER_BYTES = (long) INDIRECT_COMMAND_COUNT * 16L;
    private static final long INDIRECT_COUNT_BUFFER_BYTES = 128L * 4L;
    private static final long TILE_DISPATCH_INDIRECT_BYTES = 6L * 16L;
    private static final long CMD_OFFSET_OPAQUE_2A = (long) CMD_INDEX_OPAQUE_2A_BASE * 16L;
    private static final long CMD_OFFSET_CUTOUT_1A_2A = (long) CMD_INDEX_CUTOUT_1A_2A_BASE * 16L;
    private static final long CMD_OFFSET_CUTOUT_1B_2A = (long) CMD_INDEX_CUTOUT_1B_2A_BASE * 16L;
    private static final long CMD_OFFSET_OPAQUE_2B = (long) CMD_INDEX_OPAQUE_2B_BASE * 16L;
    private static final long CMD_OFFSET_CUTOUT_1A_2B = (long) CMD_INDEX_CUTOUT_1A_2B_BASE * 16L;
    private static final long CMD_OFFSET_CUTOUT_1B_2B = (long) CMD_INDEX_CUTOUT_1B_2B_BASE * 16L;
    private static final long CMD_OFFSET_COMPACT_DISPATCH = 96L * 16L;
    private static final long CMD_OFFSET_PASS2B_CULL_DISPATCH = 97L * 16L;
    private static final long CMD_OFFSET_END_HIZ_SPD_DISPATCH_BASE = (long) CMD_INDEX_END_HIZ_SPD_BASE * 16L;
    private static final long CMD_OFFSET_PASS2B_HIZ_SPD_DISPATCH_BASE = (long) CMD_INDEX_PASS2B_HIZ_SPD_BASE * 16L;
    private static final long CNT_OFFSET_OPAQUE_2A = 0L;
    private static final long CNT_OFFSET_OPAQUE_2B = 8L;
    private static final long CNT_OFFSET_CUTOUT_1A_2A = 116L * 4L;
    private static final long CNT_OFFSET_CUTOUT_1B_2A = 117L * 4L;
    private static final long CNT_OFFSET_CUTOUT_1A_2B = 118L * 4L;
    private static final long CNT_OFFSET_CUTOUT_1B_2B = 119L * 4L;
    private static final int MAX_DIRTY_SPANS = 4096;
    private static final int DEFAULT_IDLE_DEFRAG_MAX_MOVES = 16;
    private static final int WORKER_STAGED_AABB_EXTENT_PACK = ClusterMetaLayout.packAabbExtent(18.0f, 18.0f, 18.0f);
    private static final int DRAW_INDIRECT_COMMAND_STRIDE = 16;
    private static final int DISPATCH_INDIRECT_COMMAND_BYTES = 12;

    public record Config(
        int maxSections,
        int maxMaterials,
        int maxAxisQuads,
        int maxSubVoxelQuads,
        int maxClusters,
        long stagingSlotBytes,
        Path shaderCacheDir,
        boolean enableFp16,
        long workerStagingSlotBytes,
        int maxLightPages,
        LoadedShaderPack shaderPack
    ) {
        public Config(
            int maxSections,
            int maxMaterials,
            int maxAxisQuads,
            int maxSubVoxelQuads,
            int maxClusters,
            long stagingSlotBytes,
            Path shaderCacheDir,
            boolean enableFp16
        ) {
            this(
                maxSections,
                maxMaterials,
                maxAxisQuads,
                maxSubVoxelQuads,
                maxClusters,
                stagingSlotBytes,
                shaderCacheDir,
                enableFp16,
                WorkerStagingPool.DEFAULT_SLOT_BYTES,
                SparseLightPoolManager.DEFAULT_MAX_LIGHT_PAGES,
                null
            );
        }

        public Config(
            int maxSections,
            int maxMaterials,
            int maxAxisQuads,
            int maxSubVoxelQuads,
            int maxClusters,
            long stagingSlotBytes,
            Path shaderCacheDir,
            boolean enableFp16,
            long workerStagingSlotBytes
        ) {
            this(
                maxSections,
                maxMaterials,
                maxAxisQuads,
                maxSubVoxelQuads,
                maxClusters,
                stagingSlotBytes,
                shaderCacheDir,
                enableFp16,
                workerStagingSlotBytes,
                SparseLightPoolManager.DEFAULT_MAX_LIGHT_PAGES,
                null
            );
        }

        public Config(
            int maxSections,
            int maxMaterials,
            int maxAxisQuads,
            int maxSubVoxelQuads,
            int maxClusters,
            long stagingSlotBytes,
            Path shaderCacheDir,
            boolean enableFp16,
            long workerStagingSlotBytes,
            int maxLightPages
        ) {
            this(
                maxSections,
                maxMaterials,
                maxAxisQuads,
                maxSubVoxelQuads,
                maxClusters,
                stagingSlotBytes,
                shaderCacheDir,
                enableFp16,
                workerStagingSlotBytes,
                maxLightPages,
                null
            );
        }

        public Config withShaderPack(LoadedShaderPack pack) {
            return new Config(
                maxSections,
                maxMaterials,
                maxAxisQuads,
                maxSubVoxelQuads,
                maxClusters,
                stagingSlotBytes,
                shaderCacheDir,
                enableFp16,
                workerStagingSlotBytes,
                maxLightPages,
                pack
            );
        }

        public static Config defaults() {
            return new Config(
                SectionTableManager.DEFAULT_MAX_SECTIONS,
                MaterialAtlasRegistry.DEFAULT_CAPACITY,
                65_536,
                65_536,
                16_384,
                8L * 1024L * 1024L,
                null,
                false,
                WorkerStagingPool.DEFAULT_SLOT_BYTES,
                SparseLightPoolManager.DEFAULT_MAX_LIGHT_PAGES,
                null
            );
        }
    }

    private final Config config;
    private final GlStateTracker tracker = new GlStateTracker();
    private final VanillaGlStateGuard stateGuard = new VanillaGlStateGuard();
    private final GlVertexArray emptyVao = new GlVertexArray();
    private ExplicitFlushRingBuffer stagingRing;
    private final List<ExplicitFlushRingBuffer> retiredStagingRings = new ArrayList<>();
    private StagingDmaTransfer dmaTransfer;
    private final WorkerStagingPool workerStagingPool;
    private final ExplicitFlushRingBuffer.Allocation stagingAlloc = new ExplicitFlushRingBuffer.Allocation();
    private final GlTimestampProfiler profiler;

    private final SectionTableManager sectionTable;
    private final SparseLightPoolManager lightPool;
    private final VoxelMaskManager voxelMaskManager;
    private final ClusteredLightManager clusteredLightManager = new ClusteredLightManager();
    private final ShadowCascadeState shadowCascadeState = new ShadowCascadeState();
    private final MaterialAtlasRegistry materialRegistry;
    private final TextureArrayBucketManager textureArrayManager;
    private final BiomeColorMapManager biomeColorMap;
    private final CameraRelativeFrameState frameState = new CameraRelativeFrameState();
    private final WorldEnvironmentState environmentState = new WorldEnvironmentState();

    private final GlBuffer frameUboBuffer = new GlBuffer();
    private final GlBuffer shadowUboBuffer = new GlBuffer();
    private final GlBuffer environmentUboBuffer = new GlBuffer();
    private GlBuffer sectionTableBuffer = new GlBuffer();
    private GlBuffer sparseLightPoolBuffer = new GlBuffer();
    private GlBuffer voxelSolidMaskBuffer = new GlBuffer();
    private GlBuffer voxelApproxMaskBuffer = new GlBuffer();
    private final GlBuffer lightClusterBuffer = new GlBuffer();
    private final GlTexture2D shadowMapTex = new GlTexture2D();
    private final GlFramebuffer shadowMapFbo = new GlFramebuffer();
    private int shadowMapRes = DEFAULT_SHADOW_MAP_RES;
    private boolean shadowGeoDirty = true;
    private boolean lastShadowMapRedrawn;

    private final TranslucentPassManager translucentManager;
    private final Layer2InstanceManager layer2Manager = new Layer2InstanceManager(4096, 128);
    private final DynamicVertexRing layer3DynamicRing = new DynamicVertexRing(4096);
    private final BerGeometryCache berCache = new BerGeometryCache();
    private final GpuParticleSystem gpuParticles = new GpuParticleSystem(GpuParticleSystem.DEFAULT_MAX_PARTICLES);
    private final MsdfTextBatchRenderer msdfTextRenderer = new MsdfTextBatchRenderer(1024);
    private final DirtyGuiCache dirtyGuiCache = new DirtyGuiCache();
    private final ModCompatHook modCompatHook = new ModCompatHook();
    private GlBuffer translucentQuadBuffer = new GlBuffer();
    private final int[] translucentBucketOffsets = new int[TranslucentPassManager.BUCKET_COUNT];
    private final int[] translucentBucketCounts = new int[TranslucentPassManager.BUCKET_COUNT];
    private GlBuffer layer2VertexBuffer = new GlBuffer();
    private GlBuffer layer2MeshletBuffer = new GlBuffer();
    private GlBuffer layer2PoseBuffer = new GlBuffer();
    private GlBuffer layer2KineticBuffer = new GlBuffer();
    private GlBuffer layer2InstanceBuffer = new GlBuffer();
    private GlBuffer layer2IndirectBuffer = new GlBuffer();
    private GlBuffer layer2VisibleCounterBuffer = new GlBuffer();
    private GlBuffer layer3VertexBuffer = new GlBuffer();
    private final GlBuffer particleBuffer = new GlBuffer();
    private final GlBuffer particleIndirectBuffer = new GlBuffer();
    private final GlBuffer particleAliveBuffer = new GlBuffer();
    private GlBuffer msdfGlyphBuffer = new GlBuffer();
    private final IntBuffer particleReadbackScratch = MemoryUtil.memAllocInt(4);
    private final IntBuffer layer2ReadbackScratch = MemoryUtil.memAllocInt(1);

    private final DrsController drsController = new DrsController();
    private final VoxelClipmapCache voxelClipmapCache = new VoxelClipmapCache();
    private final GlBuffer clipmapColumnBuffer = new GlBuffer();
    private final GlTexture2D skyLutTex = new GlTexture2D();
    private GlTexture2D cloudHistoryPrevTex;
    private GlTexture2D cloudHistoryCurrTex;
    private boolean cloudHistoryValid;
    private GlTexture2D taauHistoryPrevTex;
    private GlTexture2D taauHistoryCurrTex;
    private GlTexture2D postScratchTex;
    private int phase5TexWidth = -1;
    private int phase5TexHeight = -1;
    private final GlTexture2D atmosTransmittanceTex = new GlTexture2D();
    private final GlTexture2D atmosMultiScatterTex = new GlTexture2D();
    private final GlBuffer lumenExposureBuffer = new GlBuffer();
    private GlTexture2D lumenPrevHdrTex;
    private GlTexture2D lumenGiHistoryPrevTex;
    private GlTexture2D lumenGiHistoryCurrTex;
    private GlTexture2D lumenGiScratchTex;
    private GlTexture2D lumenGiDenoisedTex;
    private GlTexture3D lumenFroxelPrevTex;
    private GlTexture3D lumenFroxelCurrTex;
    private GlTexture3D lumenFroxelIntegratedTex;
    private final GlTexture2D[] lumenBloomDownMips = new GlTexture2D[BLOOM_MIP_COUNT];
    private final GlTexture2D[] lumenBloomUpScratch = new GlTexture2D[BLOOM_MIP_COUNT - 1];
    private boolean lumenHistoryValid;
    private int lumenTexWidth = -1;
    private int lumenTexHeight = -1;
    private long lastLumenExposeNs;
    private final GlTexture3D sectionGridTex = new GlTexture3D();
    private GlBuffer axisQuadBuffer = new GlBuffer();
    private GlBuffer subVoxelQuadBuffer = new GlBuffer();
    private GlBuffer clusterMetaBuffer = new GlBuffer();
    private GlBuffer visibleClusterBuffer = new GlBuffer();
    private GlBuffer disoccludedCandidatesBuffer = new GlBuffer();
    private GlBuffer workQueueBuffer = new GlBuffer();
    private GlBuffer compactedPrimBuffer = new GlBuffer();
    private GlBuffer materialTableBuffer = new GlBuffer();
    private GlBuffer drawIndirectBuffer = new GlBuffer();
    private GlBuffer indirectCountBuffer = new GlBuffer();
    private GlBuffer sectionVisBitsetBuffer = new GlBuffer();
    private GlBuffer tileListBuffer = new GlBuffer();
    private final GlBuffer tileDispatchIndirectBuffer = new GlBuffer();
    private int tileListCapacityUints;
    private boolean textureArraysEnabled = true;

    private GlTexture2D prevHiZTex;
    private GlTexture2D currHiZTex;
    private int[] prevHiZLevelViews = new int[0];
    private int[] currHiZLevelViews = new int[0];
    private final GlTexture2D dummyHiZImageTex;
    private int hiZWidth;
    private int hiZHeight;
    private int hiZMipLevels;
    private boolean hasPrevHiZ;
    private boolean hiZCullingEnabled = true;

    private final int[] spdStepSrcViewMips = new int[4];
    private final int[] spdStepDstBaseMips = new int[4];
    private final int[] spdStepNumOutMips = new int[4];
    private final int[] spdStepSrcWidths = new int[4];
    private final int[] spdStepSrcHeights = new int[4];
    private final int[] spdStepPackedGroups = new int[4];
    private int spdStepCount;

    private long axisQuadMirrorPtr;
    private long subVoxelQuadMirrorPtr;
    private long clusterMetaMirrorPtr;
    private long sectionVisMirrorPtr;
    private long sectionVisScratchPtr;

    private int axisQuadCapacity;
    private int subVoxelQuadCapacity;
    private int clusterCapacity;
    private int bucketCapacity;
    private int compactedPrimCapacity;
    private int sectionVisWordCapacity;

    private final RangeFreeListAllocator axisQuadAllocator;
    private final RangeFreeListAllocator subVoxelQuadAllocator;
    private final GpuFreeListAllocator clusterSlotAllocator;

    private int[] clusterSectionIds;
    private int[] clusterLayerKinds;
    private int[] clusterPrimOffsets;
    private int[] clusterPrimCounts;
    private boolean[] clusterCutoutFlags;
    private boolean[] clusterLeafCutoutFlags;
    private boolean[] clusterActiveFlags;
    private int[] sectionFirstCluster;
    private int[] clusterNextInSection;
    private int clusterHighWaterMark;

    private ResizeListener resizeListener;
    private int bufferResizeCount;

    private final DirtySpanList dirtyAxisQuadSpans = new DirtySpanList();
    private final DirtySpanList dirtySubVoxelQuadSpans = new DirtySpanList();
    private final DirtySpanList dirtyClusterSpans = new DirtySpanList();

    private int[] workerCopySlots = new int[256];
    private int[] workerCopyLayerKinds = new int[256];
    private long[] workerCopySrcOffsets = new long[256];
    private long[] workerCopyDstOffsets = new long[256];
    private long[] workerCopyByteLengths = new long[256];
    private int workerCopyCount;

    private int defragScanCursor;
    private long defragMoveCount;
    private int lastIdleDefragMoves;
    private boolean defragExhausted;
    private int defragScannedSinceMove;

    private boolean useSectionVisMask;
    private boolean sectionVisDirty;
    private boolean fastStateGuard;
    private long lastFrameDmaBytes;
    private int lastVisibleSectionCount;

    private int staticFrameStreak;
    private boolean frameWorldDirty;
    private boolean currentFrameStaticHiZValid;
    private boolean hasPrevCameraSnapshot;
    private int prevStaticCamBlockX;
    private int prevStaticCamBlockY;
    private int prevStaticCamBlockZ;
    private float prevStaticCamFracX;
    private float prevStaticCamFracY;
    private float prevStaticCamFracZ;
    private final float[] prevStaticCurrViewProj = new float[16];

    private int opaqueAxisCount;
    private int opaqueSubVoxelCount;
    private int cutoutAxisCount;
    private int cutoutSubVoxelCount;
    private int leafCutoutAxisCount;

    private float leafSolidifyDistance = DEFAULT_LEAF_SOLIDIFY_DISTANCE;
    private boolean stochasticAlphaEnabled;
    private boolean gpuCounterReadbackEnabled;
    private final GlBuffer[] counterReadbackRing = new GlBuffer[COUNTER_READBACK_SLOTS];
    private final long[] counterReadbackMappedPtrs = new long[COUNTER_READBACK_SLOTS];
    private final long[] counterReadbackFences = new long[COUNTER_READBACK_SLOTS];
    private final boolean[] counterReadbackPending = new boolean[COUNTER_READBACK_SLOTS];
    private int counterReadbackWriteSlot;
    private int lastOpaque2aDraws;
    private int lastCutout2aDraws;
    private int lastOpaque2bDraws;
    private int lastCutout2bDraws;
    private int lastTotalVisClusterCount;
    private int lastPass2aVisCount;
    private int lastPass2bVisCount;
    private int lastDisoccludedCandCount;
    private int lastVisibleOverflowCount;
    private boolean lastEndHiZSkipped;
    private int lastCulledBackfaceCount;
    private int lastPromotedLeafQuadCount;
    private int lastTotalLeafQuadCount;
    private int lastPass2aTotalPrims;
    private int lastPass2bTotalPrims;
    private int lastPass2aCutoutPrims;
    private int lastPass2bCutoutPrims;
    private int lastPass2bOpaquePrims;

    private long lastDefragOrResizeNs;
    private long lastFenceWaitNs;
    private long lastGpuDispatchNs;
    private int lastFrameResizes;

    private final ProgramBinaryCache shaderCache;
    private LoadedShaderPack activeShaderPack;

    private final boolean subgroupCompactionActive;
    private final int spdHiZProgram;
    private final int pass2aCullProgram;
    private final int pass2bCullProgram;
    private final int prepareCompactProgram;
    private final int compactPrimsProgram;
    private final int finalizeIndirectProgram;
    private final int vbufferOpaqueProgram;
    private final int vbufferCutoutProgram;
    private final int tileClassifyProgram;
    private final int motionVrsProgram;
    private final int shadowMapProgram;
    private final int hybridShadowProgram;
    private final int clusteredLightCullProgram;
    private final int clusteredLightApplyProgram;
    private final int waterSsrProgram;
    private final int oitTranslucentProgram;
    private final int oitResolveProgram;
    private final int additiveSpecialProgram;
    private final int layer2CullProgram;
    private final int layer2EntityProgram;
    private final int layer3DynamicProgram;
    private final int particleUpdateProgram;
    private final int particleRenderProgram;
    private final int msdfTextProgram;
    private final int guiBlitProgram;
    private int skyLutProgram;
    private int volumetricCloudsProgram;
    private final int voxelClipmapRaymarchProgram;
    private final int taauResolveProgram;
    private final int bloomTonemapProgram;
    private final int lumenShadowAoProgram;
    private final int lumenVoxelGiProgram;
    private final int lumenGiDenoiseProgram;
    private final int lumenFroxelInjectProgram;
    private final int lumenFroxelScatterProgram;
    private final int lumenFroxelApplyProgram;
    private final int lumenBloomDownProgram;
    private final int lumenBloomUpProgram;
    private final int lumenExposureHistProgram;
    private final int lumenExposureAdaptProgram;
    private int resolveMvpProgram;
    private int resolveTileMultiBucketProgram;
    private final int[] resolveSingleBucketPrograms = new int[TextureArrayBucketManager.BUCKET_COUNT];
    private final int[] resolveDirectSingleBucketPrograms = new int[TextureArrayBucketManager.BUCKET_COUNT];
    private int resolveDirectFragMultiProgram;
    private final int[] resolveDirectFragSingleBucketPrograms = new int[TextureArrayBucketManager.BUCKET_COUNT];
    private int compositeProgram;
    private boolean fusedResolveEnabled = true;
    private boolean motionVrsEnabled;
    private boolean hybridShadowsEnabled;
    private boolean clusteredLightsEnabled;
    private boolean translucentPassEnabled;
    private boolean layer2Enabled;
    private boolean gpuParticlesEnabled;
    private boolean msdfTextEnabled;
    private boolean dirtyGuiEnabled;
    private boolean atmosphereCloudsEnabled;
    private boolean taauDrsEnabled;
    private boolean voxelClipmapsEnabled;
    private float leafShadowDensity = 0.75f;

    private final TransientResourcePool resourcePool = new TransientResourcePool();
    private final RenderGraphExecutor graphExecutor = new RenderGraphExecutor(resourcePool);
    private int graphWidth = -1;
    private int graphHeight = -1;

    // Reusable per-frame dispatch parameters (zero heap allocation)
    private int activeVanillaFboId;
    private int activeWidth;
    private int activeHeight;
    private int activeBlockAtlasTexId;
    private int activeDirectSingleBucket = -1;
    private int lastMotionVecTexId;
    private int lastOctNormalTexId;
    private int lastVrsMaskTexId;
    private int lastShadowAoTexId;

    private final GlSampler nearestClampSampler = new GlSampler();
    private final GlSampler linearClampSampler = new GlSampler();
    private final GlSampler linearRepeatSampler = new GlSampler();
    private final GlSampler nearestMipmapNearestClampSampler = new GlSampler();
    private final GlSampler nearestMipmapLinearClampSampler = new GlSampler();
    private final int[] ssboBindScratch = new int[GlStateTracker.MAX_SSBO_BINDINGS];
    private final int[] texBindScratch = new int[8];
    private final int[] samplerBindScratch = new int[8];

    private final IntBuffer clearUIntScratch = MemoryUtil.memAllocInt(4);
    private final FloatBuffer clearFloatScratch = MemoryUtil.memAllocFloat(4);
    private final GlPixelUnpackState.Snapshot prologueUnpackSnapshot = new GlPixelUnpackState.Snapshot();
    private boolean closed;

    public MvpRenderPipeline(int initialWidth, int initialHeight) throws IOException {
        this(initialWidth, initialHeight, Config.defaults());
    }

    public MvpRenderPipeline(int initialWidth, int initialHeight, Config config) throws IOException {
        this.config = Objects.requireNonNull(config, "config");
        if (initialWidth <= 0 || initialHeight <= 0) {
            throw new IllegalArgumentException("Dimensions must be > 0, got " + initialWidth + "x" + initialHeight);
        }

        GlPixelUnpackState.Snapshot initUnpackSnapshot = new GlPixelUnpackState.Snapshot();
        initUnpackSnapshot.capture();
        try {
            GlPixelUnpackState.restoreDefaultUnpackState();

            this.stagingRing = new ExplicitFlushRingBuffer(config.stagingSlotBytes());
            this.dmaTransfer = new StagingDmaTransfer(this.stagingRing);
            long workerSlotBytes = config.workerStagingSlotBytes() > 0L
                ? config.workerStagingSlotBytes()
                : WorkerStagingPool.DEFAULT_SLOT_BYTES;
            this.workerStagingPool = new WorkerStagingPool(workerSlotBytes);
            this.profiler = new GlTimestampProfiler();

            this.sectionTable = new SectionTableManager(
                config.maxSections(),
                SectionTableManager.DEFAULT_GRID_SIZE_XZ,
                SectionTableManager.DEFAULT_GRID_SIZE_Y,
                SectionTableManager.DEFAULT_GRID_SIZE_XZ
            );
            this.sectionTable.setEvictionListener(this::removeSectionGeometry);
            int configuredMaxLightPages = config.maxLightPages() > 0
                ? config.maxLightPages()
                : SparseLightPoolManager.DEFAULT_MAX_LIGHT_PAGES;
            this.lightPool = new SparseLightPoolManager(this.sectionTable, configuredMaxLightPages);
            this.voxelMaskManager = new VoxelMaskManager(this.sectionTable.maxSections());
            this.translucentManager = new TranslucentPassManager(this.sectionTable.maxSections() + 1, 2048);
            this.sectionTable.setUnloadListener(sectionId -> {
                this.lightPool.onSectionUnloaded(sectionId);
                this.voxelMaskManager.clearSection(sectionId);
                this.shadowGeoDirty = true;
            });
            this.materialRegistry = new MaterialAtlasRegistry(config.maxMaterials());
            this.shaderCache = config.shaderCacheDir() != null ? new ProgramBinaryCache(config.shaderCacheDir()) : null;
            this.activeShaderPack = config.shaderPack();
            this.textureArrayManager = new TextureArrayBucketManager(
                TextureArrayBucketManager.MAX_LAYERS_PER_BUCKET,
                TextureArrayBucketManager.DEFAULT_INITIAL_LAYERS,
                this.shaderCache
            );
            this.biomeColorMap = new BiomeColorMapManager();

            this.nearestClampSampler.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
            this.nearestClampSampler.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.nearestClampSampler.setLabel("sampler_nearest_clamp");

            this.linearClampSampler.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
            this.linearClampSampler.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            org.lwjgl.opengl.GL33C.glSamplerParameteri(this.linearClampSampler.id(), GL12C.GL_TEXTURE_WRAP_R, GL12C.GL_CLAMP_TO_EDGE);
            this.linearClampSampler.setLabel("sampler_linear_clamp");

            this.linearRepeatSampler.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
            this.linearRepeatSampler.setWrap(GL11C.GL_REPEAT, GL11C.GL_REPEAT);
            this.linearRepeatSampler.setLabel("sampler_linear_repeat");

            this.nearestMipmapNearestClampSampler.setFilter(GL11C.GL_NEAREST_MIPMAP_NEAREST, GL11C.GL_NEAREST);
            this.nearestMipmapNearestClampSampler.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.nearestMipmapNearestClampSampler.setLabel("sampler_nearest_mip_nearest_clamp");

            this.nearestMipmapLinearClampSampler.setFilter(GL11C.GL_NEAREST_MIPMAP_LINEAR, GL11C.GL_NEAREST);
            this.nearestMipmapLinearClampSampler.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.nearestMipmapLinearClampSampler.setLabel("sampler_nearest_mip_linear_clamp");

            this.emptyVao.setLabel("empty_vao");

            this.axisQuadCapacity = config.maxAxisQuads();
            this.subVoxelQuadCapacity = config.maxSubVoxelQuads();
            this.clusterCapacity = config.maxClusters();
            int maxBucketBySsbo = (int) (MAX_SSBO_BYTES / 16L);
            this.bucketCapacity = Math.min(maxBucketBySsbo, Math.max(1024, Math.max(axisQuadCapacity, subVoxelQuadCapacity)));
            this.compactedPrimCapacity = this.bucketCapacity * 4;
            this.sectionVisWordCapacity = Math.max(4, (sectionTable.maxSections() + 1 + 31) >>> 5);

            this.axisQuadAllocator = new RangeFreeListAllocator(this.axisQuadCapacity);
            this.subVoxelQuadAllocator = new RangeFreeListAllocator(this.subVoxelQuadCapacity);
            this.clusterSlotAllocator = new GpuFreeListAllocator(this.clusterCapacity);

            this.frameUboBuffer.allocateImmutable(FrameUboLayout.SIZE_BYTES, 0);
            this.frameUboBuffer.setLabel("frameUboBuffer");
            this.shadowUboBuffer.allocateImmutable(SHADOW_UBO_BYTES, 0);
            this.shadowUboBuffer.setLabel("shadowUboBuffer");
            this.environmentUboBuffer.allocateImmutable(EnvironmentUboLayout.SIZE_BYTES, 0);
            this.environmentUboBuffer.setLabel("environmentUboBuffer");
            this.sectionTableBuffer.allocateImmutable(sectionTable.sectionInfoBufferBytes(), 0);
            this.sectionTableBuffer.setLabel("sectionTableBuffer");
            this.sparseLightPoolBuffer.allocateImmutable(lightPool.bufferBytes(), 0);
            this.sparseLightPoolBuffer.setLabel("sparseLightPoolBuffer");
            this.voxelSolidMaskBuffer.allocateImmutable(voxelMaskManager.totalBufferBytes(), 0);
            this.voxelSolidMaskBuffer.setLabel("voxelSolidMaskBuffer");
            this.voxelApproxMaskBuffer.allocateImmutable(voxelMaskManager.totalBufferBytes(), 0);
            this.voxelApproxMaskBuffer.setLabel("voxelApproxMaskBuffer");
            this.lightClusterBuffer.allocateImmutable(ClusteredLightManager.TOTAL_BUFFER_BYTES, 0);
            this.lightClusterBuffer.setLabel("lightClusterBuffer");
            this.shadowMapTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, shadowMapRes, shadowMapRes);
            this.shadowMapTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
            this.shadowMapTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.shadowMapTex.setLabel("shadowMapTex");
            this.shadowMapFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, this.shadowMapTex, 0);
            this.shadowMapFbo.setDrawBuffer(GL11C.GL_NONE);
            this.shadowMapFbo.assertComplete();
            this.sectionGridTex.allocateImmutable(
                1,
                GL30C.GL_R32UI,
                sectionTable.gridSizeX(),
                sectionTable.gridSizeY(),
                sectionTable.gridSizeZ()
            );
            this.sectionGridTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
            this.sectionGridTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.sectionGridTex.setLabel("sectionGridTex");
            clearUIntScratch.put(0, 0).position(0).limit(1);
            GL45C.glClearTexImage(sectionGridTex.id(), 0, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, clearUIntScratch);
            clearUIntScratch.limit(4);

            this.dummyHiZImageTex = new GlTexture2D();
            this.dummyHiZImageTex.allocateImmutable(1, GL30C.GL_R32F, 1, 1);
            this.dummyHiZImageTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
            this.dummyHiZImageTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.dummyHiZImageTex.setLabel("dummyHiZImageTex");

            this.axisQuadBuffer.allocateImmutable((long) axisQuadCapacity * PackedAxisQuadLayout.SIZE_BYTES, 0);
            this.axisQuadBuffer.setLabel("axisQuadBuffer");
            this.subVoxelQuadBuffer.allocateImmutable((long) subVoxelQuadCapacity * SubVoxelQuadLayout.SIZE_BYTES, 0);
            this.subVoxelQuadBuffer.setLabel("subVoxelQuadBuffer");
            this.clusterMetaBuffer.allocateImmutable((long) clusterCapacity * ClusterMetaLayout.SIZE_BYTES, 0);
            this.clusterMetaBuffer.setLabel("clusterMetaBuffer");
            this.visibleClusterBuffer.allocateImmutable((long) clusterCapacity * 4L, 0);
            this.visibleClusterBuffer.setLabel("visibleClusterBuffer");
            this.disoccludedCandidatesBuffer.allocateImmutable((long) clusterCapacity * 4L, 0);
            this.disoccludedCandidatesBuffer.setLabel("disoccludedCandidatesBuffer");
            this.workQueueBuffer.allocateImmutable((long) clusterCapacity * 4L, 0);
            this.workQueueBuffer.setLabel("workQueueBuffer");
            this.compactedPrimBuffer.allocateImmutable((long) compactedPrimCapacity * 4L, 0);
            this.compactedPrimBuffer.setLabel("compactedPrimBuffer");
            this.materialTableBuffer.allocateImmutable(materialRegistry.bufferBytes(), 0);
            this.materialTableBuffer.setLabel("materialTableBuffer");
            this.drawIndirectBuffer.allocateImmutable(INDIRECT_COMMAND_BUFFER_BYTES, 0);
            this.drawIndirectBuffer.setLabel("drawIndirectBuffer");
            this.indirectCountBuffer.allocateImmutable(INDIRECT_COUNT_BUFFER_BYTES, 0);
            this.indirectCountBuffer.setLabel("indirectCountBuffer");
            int counterStorageFlags = GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_READ_BIT | GL44C.GL_CLIENT_STORAGE_BIT;
            int counterMapFlags = GL44C.GL_MAP_PERSISTENT_BIT | GL30C.GL_MAP_READ_BIT;
            for (int i = 0; i < COUNTER_READBACK_SLOTS; i++) {
                GlBuffer rb = new GlBuffer();
                rb.allocateImmutable(COUNTER_READBACK_BYTES, counterStorageFlags);
                rb.setLabel("counterReadbackRing_" + i);
                java.nio.ByteBuffer mapped = GL45C.glMapNamedBufferRange(rb.id(), 0L, COUNTER_READBACK_BYTES, counterMapFlags);
                if (mapped == null) {
                    rb.close();
                    throw new IllegalStateException("glMapNamedBufferRange failed for counterReadbackRing[" + i + "]");
                }
                this.counterReadbackRing[i] = rb;
                this.counterReadbackMappedPtrs[i] = MemoryUtil.memAddress(mapped);
            }
            this.sectionVisBitsetBuffer.allocateImmutable((long) sectionVisWordCapacity * 4L, 0);
            this.sectionVisBitsetBuffer.setLabel("sectionVisBitsetBuffer");
            this.sectionVisBitsetBuffer.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
            this.tileDispatchIndirectBuffer.allocateImmutable(TILE_DISPATCH_INDIRECT_BYTES, 0);
            this.tileDispatchIndirectBuffer.setLabel("tileDispatchIndirectBuffer");
            int initTilesX = Math.max(1, (initialWidth + 7) >>> 3);
            int initTilesY = Math.max(1, (initialHeight + 7) >>> 3);
            this.tileListCapacityUints = Math.max(1024, initTilesX * initTilesY * 6);
            this.tileListBuffer.allocateImmutable((long) this.tileListCapacityUints * 4L, 0);
            this.tileListBuffer.setLabel("tileListBuffer");

            this.translucentQuadBuffer.allocateImmutable(4096L, 0);
            this.translucentQuadBuffer.setLabel("translucentQuadBuffer");
            this.layer2VertexBuffer.allocateImmutable(4096L, 0);
            this.layer2VertexBuffer.setLabel("layer2VertexBuffer");
            this.layer2MeshletBuffer.allocateImmutable(1024L, 0);
            this.layer2MeshletBuffer.setLabel("layer2MeshletBuffer");
            this.layer2PoseBuffer.allocateImmutable(1024L, 0);
            this.layer2PoseBuffer.setLabel("layer2PoseBuffer");
            this.layer2KineticBuffer.allocateImmutable(1024L, 0);
            this.layer2KineticBuffer.setLabel("layer2KineticBuffer");
            this.layer2InstanceBuffer.allocateImmutable(1024L, 0);
            this.layer2InstanceBuffer.setLabel("layer2InstanceBuffer");
            this.layer2IndirectBuffer.allocateImmutable(128L * 16L, 0);
            this.layer2IndirectBuffer.setLabel("layer2IndirectBuffer");
            this.layer2VisibleCounterBuffer.allocateImmutable(4096L * 4L, 0);
            this.layer2VisibleCounterBuffer.setLabel("layer2VisibleCounterBuffer");
            this.layer3VertexBuffer.allocateImmutable(4096L, 0);
            this.layer3VertexBuffer.setLabel("layer3VertexBuffer");
            this.particleBuffer.allocateImmutable(
                (long) GpuParticleSystem.DEFAULT_MAX_PARTICLES * GpuParticleSystem.PARTICLE_STRIDE_BYTES, 0
            );
            this.particleBuffer.setLabel("particleBuffer");
            this.particleIndirectBuffer.allocateImmutable(16L, GL44C.GL_DYNAMIC_STORAGE_BIT);
            this.particleIndirectBuffer.setLabel("particleIndirectBuffer");
            particleReadbackScratch.put(0, 6).put(1, 0).put(2, 0).put(3, 0);
            this.particleIndirectBuffer.subData(0L, 16L, MemoryUtil.memAddress(particleReadbackScratch));
            this.particleAliveBuffer.allocateImmutable((long) GpuParticleSystem.DEFAULT_MAX_PARTICLES * 4L, 0);
            this.particleAliveBuffer.setLabel("particleAliveBuffer");
            this.msdfGlyphBuffer.allocateImmutable(1024L, 0);
            this.msdfGlyphBuffer.setLabel("msdfGlyphBuffer");
            this.clipmapColumnBuffer.allocateImmutable(
                (long) VoxelClipmapCache.MAX_ACTIVE_COLUMNS * VoxelClipmapCache.COLUMN_STRIDE_BYTES, 0
            );
            this.clipmapColumnBuffer.setLabel("clipmapColumnBuffer");
            this.skyLutTex.allocateImmutable(1, GL30C.GL_RGBA16F, 256, 128);
            this.skyLutTex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
            this.skyLutTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.skyLutTex.setLabel("skyLutTex");
            clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
            GL45C.glClearTexImage(this.skyLutTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_FLOAT, clearFloatScratch);

            this.atmosTransmittanceTex.allocateImmutable(
                1,
                GL30C.GL_RGBA16F,
                PhysicalAtmospherePrecomputer.TRANSMITTANCE_WIDTH,
                PhysicalAtmospherePrecomputer.TRANSMITTANCE_HEIGHT
            );
            this.atmosTransmittanceTex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
            this.atmosTransmittanceTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.atmosTransmittanceTex.setLabel("atmosTransmittanceTex");

            this.atmosMultiScatterTex.allocateImmutable(
                1,
                GL30C.GL_RGBA16F,
                PhysicalAtmospherePrecomputer.MULTI_SCATTER_SIZE,
                PhysicalAtmospherePrecomputer.MULTI_SCATTER_SIZE
            );
            this.atmosMultiScatterTex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
            this.atmosMultiScatterTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            this.atmosMultiScatterTex.setLabel("atmosMultiScatterTex");

            uploadPhysicalAtmosphereLuts();

            this.lumenExposureBuffer.allocateImmutable(LUMEN_EXPOSURE_BUFFER_BYTES, GL44C.GL_DYNAMIC_STORAGE_BIT);
            this.lumenExposureBuffer.setLabel("lumenExposureBuffer");
            this.lumenExposureBuffer.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
            clearFloatScratch.clear();
            clearFloatScratch.put(0, 0.26f).put(1, 1.0f).put(2, 0.0f).put(3, 0.0f);
            this.lumenExposureBuffer.subData(1024L, 16L, MemoryUtil.memAddress(clearFloatScratch));
            clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
            this.lastLumenExposeNs = System.nanoTime();

            this.axisQuadMirrorPtr = MemoryUtil.nmemCalloc(axisQuadCapacity, PackedAxisQuadLayout.SIZE_BYTES);
            this.subVoxelQuadMirrorPtr = MemoryUtil.nmemCalloc(subVoxelQuadCapacity, SubVoxelQuadLayout.SIZE_BYTES);
            this.clusterMetaMirrorPtr = MemoryUtil.nmemCalloc(clusterCapacity, ClusterMetaLayout.SIZE_BYTES);
            this.sectionVisMirrorPtr = MemoryUtil.nmemCalloc(sectionVisWordCapacity, 4L);
            this.sectionVisScratchPtr = MemoryUtil.nmemCalloc(sectionVisWordCapacity, 4L);

            this.clusterSectionIds = new int[clusterCapacity];
            this.clusterLayerKinds = new int[clusterCapacity];
            this.clusterPrimOffsets = new int[clusterCapacity];
            this.clusterPrimCounts = new int[clusterCapacity];
            this.clusterCutoutFlags = new boolean[clusterCapacity];
            this.clusterLeafCutoutFlags = new boolean[clusterCapacity];
            this.clusterActiveFlags = new boolean[clusterCapacity];
            this.sectionFirstCluster = new int[sectionTable.maxSections() + 1];
            Arrays.fill(this.sectionFirstCluster, -1);
            this.clusterNextInSection = new int[clusterCapacity];
            Arrays.fill(this.clusterNextInSection, -1);

            clearUIntScratch.put(0, 0).put(1, 0).put(2, 0).put(3, 0);
            clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);

            GlShaderCompiler compiler = new GlShaderCompiler(createClasspathPreprocessor(this.activeShaderPack));
            this.subgroupCompactionActive = GlShaderCompiler.SubgroupSupport.detectFromCurrentContext().isSupported();
            this.layer2Manager.probeCapabilities(GlOptionalCapabilities.queryFromCurrentContext());

            this.spdHiZProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/cull/spd_hiz.comp",
                false,
                false
            );
            this.pass2aCullProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/cull/pass2a_cull.comp",
                false,
                false
            );
            this.pass2bCullProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/cull/pass2b_cull.comp",
                false,
                false
            );
            this.prepareCompactProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/cull/prepare_compact.comp",
                false,
                false
            );
            this.compactPrimsProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/cull/compact_prims.comp",
                false,
                true
            );
            this.finalizeIndirectProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/cull/finalize_indirect.comp",
                false,
                false
            );

            this.vbufferOpaqueProgram = compileGraphicsShader(
                compiler,
                shaderCache,
                "shaders/vbuffer/vbuffer_opaque.vert",
                "shaders/vbuffer/vbuffer_opaque.frag",
                false
            );
            this.vbufferCutoutProgram = compileGraphicsShader(
                compiler,
                shaderCache,
                "shaders/vbuffer/vbuffer_cutout.vert",
                "shaders/vbuffer/vbuffer_cutout.frag",
                false
            );
            this.tileClassifyProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/resolve/tile_classify_mvp.comp",
                false,
                false
            );
            this.motionVrsProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/resolve/motion_vrs.comp",
                false,
                false
            );
            this.shadowMapProgram = compileGraphicsShader(
                compiler,
                shaderCache,
                "shaders/shadow/shadow_map.vert",
                "shaders/shadow/shadow_map.frag",
                false
            );
            this.hybridShadowProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/shadow/hybrid_shadow_dda.comp",
                false,
                false
            );
            this.clusteredLightCullProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/light/clustered_light_cull.comp",
                false,
                false
            );
            this.clusteredLightApplyProgram = compileComputeShader(
                compiler,
                shaderCache,
                "shaders/light/clustered_light_apply.comp",
                false,
                false
            );
            this.waterSsrProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/forward/water_ssr.vert", "shaders/forward/water_ssr.frag", false
            );
            this.oitTranslucentProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/forward/oit_translucent.vert", "shaders/forward/oit_translucent.frag", false
            );
            this.oitResolveProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/composite/composite_to_vanilla.vert", "shaders/forward/oit_resolve.frag", false
            );
            this.additiveSpecialProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/forward/additive_special.vert", "shaders/forward/additive_special.frag", false
            );
            this.layer2CullProgram = compileComputeShader(
                compiler, shaderCache, "shaders/cull/pass2a_layer2_cull.comp", false, false
            );
            this.layer2EntityProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/forward/layer2_entity.vert", "shaders/forward/layer2_entity.frag", false
            );
            this.layer3DynamicProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/forward/layer3_dynamic.vert", "shaders/forward/layer3_dynamic.frag", false
            );
            this.particleUpdateProgram = compileComputeShader(
                compiler, shaderCache, "shaders/particles/particle_update.comp", false, false
            );
            this.particleRenderProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/particles/particle_render.vert", "shaders/particles/particle_render.frag", false
            );
            this.msdfTextProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/forward/msdf_text.vert", "shaders/forward/msdf_text.frag", false
            );
            this.guiBlitProgram = compileGraphicsShader(
                compiler, shaderCache, "shaders/composite/composite_to_vanilla.vert", "shaders/post/gui_blit.frag", false
            );
            this.voxelClipmapRaymarchProgram = compileComputeShader(
                compiler, shaderCache, "shaders/clipmap/voxel_clipmap_raymarch.comp", false, false
            );
            this.taauResolveProgram = compileComputeShader(
                compiler, shaderCache, "shaders/post/taau_resolve.comp", false, false
            );
            this.bloomTonemapProgram = compileComputeShader(
                compiler, shaderCache, "shaders/post/bloom_tonemap.comp", false, false
            );
            this.lumenShadowAoProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_shadow_ao.comp", false, false
            );
            this.lumenVoxelGiProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_voxel_gi.comp", false, false
            );
            this.lumenGiDenoiseProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_gi_denoise.comp", false, false
            );
            this.lumenFroxelInjectProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_froxel_inject.comp", false, false
            );
            this.lumenFroxelScatterProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_froxel_scatter.comp", false, false
            );
            this.lumenFroxelApplyProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_froxel_apply.comp", false, false
            );
            this.lumenBloomDownProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_bloom_down.comp", false, false
            );
            this.lumenBloomUpProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_bloom_up.comp", false, false
            );
            this.lumenExposureHistProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_exposure_hist.comp", false, false
            );
            this.lumenExposureAdaptProgram = compileComputeShader(
                compiler, shaderCache, "shaders/lumen/lumen_exposure_adapt.comp", false, false
            );
            ShaderPackPrograms packPrograms = compileShaderPackPrograms(compiler, shaderCache, this.activeShaderPack);
            installShaderPackPrograms(packPrograms, false);

            rebuildGraphForResolution(initialWidth, initialHeight);
        } finally {
            initUnpackSnapshot.restore();
        }
    }

    public void setResizeListener(ResizeListener listener) {
        this.resizeListener = listener;
    }

    public void setFastStateGuard(boolean fastStateGuard) {
        this.fastStateGuard = fastStateGuard;
    }

    public void setDebugGroupsEnabled(boolean enabled) {
        graphExecutor.setDebugGroupsEnabled(enabled);
    }

    public LoadedShaderPack activeShaderPack() {
        return activeShaderPack;
    }

    public boolean isFp16Enabled() {
        return config.enableFp16();
    }

    public void setFusedResolveEnabled(boolean enabled) {
        this.fusedResolveEnabled = enabled;
    }

    public boolean isFusedResolveEnabled() {
        return fusedResolveEnabled;
    }

    public boolean isFusedResolveActive() {
        return fusedResolveEnabled
            && !clusteredLightsEnabled
            && !phase4ForwardActive()
            && !phase5PostActive()
            && (activeShaderPack == null || !activeShaderPack.hasPostShader());
    }

    public boolean isCustomSkyActive() {
        return atmosphereCloudsEnabled || (activeShaderPack != null && activeShaderPack.hasSkyShader());
    }

    public boolean isLumenPhotorealActive() {
        return activeShaderPack != null && "1".equals(activeShaderPack.manifest().defines().get("EUROPIUM_LUMEN"));
    }

    private void uploadPhysicalAtmosphereLuts() {
        float[] transData = PhysicalAtmospherePrecomputer.computeTransmittanceLutRgba32f();
        float[] msData = PhysicalAtmospherePrecomputer.computeMultiScatterLutRgba32f(transData);
        FloatBuffer transBuf = MemoryUtil.memAllocFloat(transData.length);
        FloatBuffer msBuf = MemoryUtil.memAllocFloat(msData.length);
        try {
            transBuf.put(transData).flip();
            this.atmosTransmittanceTex.uploadSubImage(
                0,
                0,
                0,
                PhysicalAtmospherePrecomputer.TRANSMITTANCE_WIDTH,
                PhysicalAtmospherePrecomputer.TRANSMITTANCE_HEIGHT,
                GL11C.GL_RGBA,
                GL11C.GL_FLOAT,
                MemoryUtil.memAddress(transBuf)
            );
            msBuf.put(msData).flip();
            this.atmosMultiScatterTex.uploadSubImage(
                0,
                0,
                0,
                PhysicalAtmospherePrecomputer.MULTI_SCATTER_SIZE,
                PhysicalAtmospherePrecomputer.MULTI_SCATTER_SIZE,
                GL11C.GL_RGBA,
                GL11C.GL_FLOAT,
                MemoryUtil.memAddress(msBuf)
            );
        } finally {
            MemoryUtil.memFree(msBuf);
            MemoryUtil.memFree(transBuf);
        }
    }

    public boolean phase5PostActive() {
        return isCustomSkyActive() || taauDrsEnabled || (voxelClipmapsEnabled && voxelClipmapCache.isEffectivelyEnabled());
    }

    public void setAtmosphereCloudsEnabled(boolean enabled) {
        boolean beforeP3 = phase3ResourcesActive();
        boolean beforeP5 = phase5PostActive();
        this.atmosphereCloudsEnabled = enabled;
        this.cloudHistoryValid = false;
        if (beforeP3 != phase3ResourcesActive() || beforeP5 != phase5PostActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isAtmosphereCloudsEnabled() {
        return atmosphereCloudsEnabled;
    }

    public void setTaauDrsEnabled(boolean enabled) {
        boolean beforeP3 = phase3ResourcesActive();
        boolean beforeP5 = phase5PostActive();
        this.taauDrsEnabled = enabled;
        this.drsController.setEnabled(enabled);
        if (beforeP3 != phase3ResourcesActive() || beforeP5 != phase5PostActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isTaauDrsEnabled() {
        return taauDrsEnabled;
    }

    public void setVoxelClipmapsEnabled(boolean enabled) {
        boolean beforeP5 = phase5PostActive();
        this.voxelClipmapsEnabled = enabled;
        this.voxelClipmapCache.setUserEnabled(enabled);
        if (beforeP5 != phase5PostActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isVoxelClipmapsEnabled() {
        return voxelClipmapsEnabled && voxelClipmapCache.isEffectivelyEnabled();
    }

    public DrsController drsController() {
        return drsController;
    }

    public VoxelClipmapCache voxelClipmapCache() {
        return voxelClipmapCache;
    }

    public int skyLutTexId() {
        return skyLutTex.id();
    }

    public boolean phase4ForwardActive() {
        return translucentPassEnabled || layer2Enabled || gpuParticlesEnabled;
    }

    public void setTranslucentPassEnabled(boolean enabled) {
        boolean before = phase4ForwardActive();
        this.translucentPassEnabled = enabled;
        if (before != phase4ForwardActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isTranslucentPassEnabled() {
        return translucentPassEnabled;
    }

    public void setLayer2Enabled(boolean enabled) {
        boolean before = phase4ForwardActive();
        this.layer2Enabled = enabled;
        if (before != phase4ForwardActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isLayer2Enabled() {
        return layer2Enabled;
    }

    public void setGpuParticlesEnabled(boolean enabled) {
        boolean before = phase4ForwardActive();
        this.gpuParticlesEnabled = enabled;
        if (before != phase4ForwardActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isGpuParticlesEnabled() {
        return gpuParticlesEnabled;
    }

    public void setMsdfTextEnabled(boolean enabled) {
        this.msdfTextEnabled = enabled;
    }

    public boolean isMsdfTextEnabled() {
        return msdfTextEnabled;
    }

    public void setDirtyGuiEnabled(boolean enabled) {
        this.dirtyGuiEnabled = enabled;
    }

    public boolean isDirtyGuiEnabled() {
        return dirtyGuiEnabled;
    }

    public TranslucentPassManager translucentManager() {
        return translucentManager;
    }

    public Layer2InstanceManager layer2Manager() {
        return layer2Manager;
    }

    public DynamicVertexRing layer3DynamicRing() {
        return layer3DynamicRing;
    }

    public int lastLayer2InstanceCount() {
        return layer2Enabled ? layer2Manager.instanceCount() : 0;
    }

    public int lastLayer3VertexCount() {
        return layer2Enabled ? layer3DynamicRing.vertexCount() : 0;
    }

    public BerGeometryCache berCache() {
        return berCache;
    }

    public GpuParticleSystem gpuParticles() {
        return gpuParticles;
    }

    public MsdfTextBatchRenderer msdfTextRenderer() {
        return msdfTextRenderer;
    }

    public DirtyGuiCache dirtyGuiCache() {
        return dirtyGuiCache;
    }

    public ModCompatHook modCompatHook() {
        return modCompatHook;
    }

    public boolean phase3ResourcesActive() {
        return motionVrsEnabled
            || hybridShadowsEnabled
            || clusteredLightsEnabled
            || isCustomSkyActive()
            || taauDrsEnabled;
    }

    public void setMotionVrsEnabled(boolean enabled) {
        boolean before = phase3ResourcesActive();
        this.motionVrsEnabled = enabled;
        if (before != phase3ResourcesActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isMotionVrsEnabled() {
        return motionVrsEnabled;
    }

    public void setHybridShadowsEnabled(boolean enabled) {
        boolean before = phase3ResourcesActive();
        this.hybridShadowsEnabled = enabled;
        if (enabled) {
            this.shadowGeoDirty = true;
            this.shadowCascadeState.invalidateStaticCache();
        }
        if (before != phase3ResourcesActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isHybridShadowsEnabled() {
        return hybridShadowsEnabled;
    }

    public void setClusteredLightsEnabled(boolean enabled) {
        boolean before = phase3ResourcesActive();
        this.clusteredLightsEnabled = enabled;
        if (before != phase3ResourcesActive()) {
            this.graphWidth = -1;
        }
    }

    public boolean isClusteredLightsEnabled() {
        return clusteredLightsEnabled;
    }

    public boolean lastShadowMapRedrawn() {
        return lastShadowMapRedrawn;
    }

    public int lastMotionVecTexId() {
        return lastMotionVecTexId;
    }

    public int lastOctNormalTexId() {
        return lastOctNormalTexId;
    }

    public int lastVrsMaskTexId() {
        return lastVrsMaskTexId;
    }

    public int lastShadowAoTexId() {
        return lastShadowAoTexId;
    }

    public VoxelMaskManager voxelMaskManager() {
        return voxelMaskManager;
    }

    public ClusteredLightManager clusteredLightManager() {
        return clusteredLightManager;
    }

    public ShadowCascadeState shadowCascadeState() {
        return shadowCascadeState;
    }

    public void uploadSectionVoxelMasks(int sectionId, long solidPtr, long approxPtr) {
        ensureOpen();
        if (sectionId <= SectionTableManager.UNLOADED_SECTION_ID || !sectionTable.isSectionLoaded(sectionId)) {
            return;
        }
        voxelMaskManager.ensureCapacity(sectionTable.maxSections());
        voxelMaskManager.setSectionMasks(sectionId, solidPtr, approxPtr);
        this.shadowGeoDirty = true;
    }

    /**
     * Atomically hot-reloads Resolve and Composite shader programs for {@code newPack} without
     * discarding uploaded section geometry, texture arrays, or sparse light pages.
     *
     * <p>If compilation fails for any stage, all partially created program handles are deleted and
     * the previous shaderpack remains active.
     */
    public void reloadShaderPack(LoadedShaderPack newPack) throws IOException {
        ensureOpen();
        boolean beforeP3 = phase3ResourcesActive();
        boolean beforeP5 = phase5PostActive();
        boolean beforeLumen = isLumenPhotorealActive();
        GlShaderCompiler compiler = new GlShaderCompiler(createClasspathPreprocessor(newPack));
        ShaderPackPrograms compiled = compileShaderPackPrograms(compiler, shaderCache, newPack);
        installShaderPackPrograms(compiled, true);
        this.activeShaderPack = newPack;
        this.cloudHistoryValid = false;
        this.lumenHistoryValid = false;
        if (beforeP3 != phase3ResourcesActive()
            || beforeP5 != phase5PostActive()
            || beforeLumen != isLumenPhotorealActive()) {
            this.graphWidth = -1;
        }
    }

    private ShaderPackPrograms compileShaderPackPrograms(
        GlShaderCompiler compiler,
        ProgramBinaryCache cache,
        LoadedShaderPack pack
    ) throws IOException {
        int newResolveMvp = 0;
        int newResolveTileMulti = 0;
        int[] newSingleBucket = new int[TextureArrayBucketManager.BUCKET_COUNT];
        int[] newDirectSingleBucket = new int[TextureArrayBucketManager.BUCKET_COUNT];
        int newDirectFragMulti = 0;
        int[] newDirectFragSingleBucket = new int[TextureArrayBucketManager.BUCKET_COUNT];
        int newComposite = 0;
        int newSkyLut = 0;
        int newVolumetricClouds = 0;
        try {
            Map<String, String> resolveBaseDefines = pack != null
                ? pack.buildResolveDefines(Collections.emptyMap())
                : Collections.emptyMap();
            Map<String, String> resolveTileMultiDefines = pack != null
                ? pack.buildResolveDefines(Map.of("USE_TILE_LIST", "1"))
                : Map.of("USE_TILE_LIST", "1");
            Map<String, String> compositeDefines = pack != null
                ? pack.buildCompositeDefines()
                : Collections.emptyMap();
            Map<String, String> skyDefines = pack != null
                ? pack.buildSkyDefines()
                : Collections.emptyMap();

            newResolveMvp = compileComputeShader(
                compiler,
                cache,
                "shaders/resolve/resolve_mvp.comp",
                resolveBaseDefines,
                config.enableFp16(),
                false
            );
            newResolveTileMulti = compileComputeShader(
                compiler,
                cache,
                "shaders/resolve/resolve_mvp.comp",
                resolveTileMultiDefines,
                config.enableFp16(),
                false
            );
            newDirectFragMulti = compileGraphicsShader(
                compiler,
                cache,
                "shaders/composite/composite_to_vanilla.vert",
                "shaders/resolve/resolve_direct.frag",
                resolveBaseDefines,
                config.enableFp16()
            );
            for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                Map<String, String> singleTileDefines = Map.of("SINGLE_BUCKET_ID", String.valueOf(b), "USE_TILE_LIST", "1");
                Map<String, String> singleDirectDefines = Map.of("SINGLE_BUCKET_ID", String.valueOf(b));
                Map<String, String> effectiveSingleDirectDefines = pack != null
                    ? pack.buildResolveDefines(singleDirectDefines)
                    : singleDirectDefines;
                newSingleBucket[b] = compileComputeShader(
                    compiler,
                    cache,
                    "shaders/resolve/resolve_mvp.comp",
                    pack != null ? pack.buildResolveDefines(singleTileDefines) : singleTileDefines,
                    config.enableFp16(),
                    false
                );
                newDirectSingleBucket[b] = compileComputeShader(
                    compiler,
                    cache,
                    "shaders/resolve/resolve_mvp.comp",
                    effectiveSingleDirectDefines,
                    config.enableFp16(),
                    false
                );
                newDirectFragSingleBucket[b] = compileGraphicsShader(
                    compiler,
                    cache,
                    "shaders/composite/composite_to_vanilla.vert",
                    "shaders/resolve/resolve_direct.frag",
                    effectiveSingleDirectDefines,
                    config.enableFp16()
                );
            }
            newComposite = compileGraphicsShader(
                compiler,
                cache,
                "shaders/composite/composite_to_vanilla.vert",
                "shaders/composite/composite_to_vanilla.frag",
                compositeDefines,
                false
            );
            newSkyLut = compileComputeShader(
                compiler,
                cache,
                "shaders/atmosphere/sky_lut.comp",
                skyDefines,
                false,
                false
            );
            newVolumetricClouds = compileComputeShader(
                compiler,
                cache,
                "shaders/atmosphere/volumetric_clouds.comp",
                skyDefines,
                false,
                false
            );
            return new ShaderPackPrograms(
                newResolveMvp,
                newResolveTileMulti,
                newSingleBucket,
                newDirectSingleBucket,
                newDirectFragMulti,
                newDirectFragSingleBucket,
                newComposite,
                newSkyLut,
                newVolumetricClouds
            );
        } catch (IOException | RuntimeException ex) {
            deleteProgramIfValid(newResolveMvp);
            deleteProgramIfValid(newResolveTileMulti);
            deleteProgramIfValid(newDirectFragMulti);
            for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                deleteProgramIfValid(newSingleBucket[b]);
                deleteProgramIfValid(newDirectSingleBucket[b]);
                deleteProgramIfValid(newDirectFragSingleBucket[b]);
            }
            deleteProgramIfValid(newComposite);
            deleteProgramIfValid(newSkyLut);
            deleteProgramIfValid(newVolumetricClouds);
            throw ex;
        }
    }

    private void installShaderPackPrograms(ShaderPackPrograms next, boolean deletePrevious) {
        if (deletePrevious) {
            deleteProgramIfValid(this.resolveMvpProgram);
            deleteProgramIfValid(this.resolveTileMultiBucketProgram);
            deleteProgramIfValid(this.resolveDirectFragMultiProgram);
            for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                deleteProgramIfValid(this.resolveSingleBucketPrograms[b]);
                deleteProgramIfValid(this.resolveDirectSingleBucketPrograms[b]);
                deleteProgramIfValid(this.resolveDirectFragSingleBucketPrograms[b]);
            }
            deleteProgramIfValid(this.compositeProgram);
            deleteProgramIfValid(this.skyLutProgram);
            deleteProgramIfValid(this.volumetricCloudsProgram);
        }
        this.resolveMvpProgram = next.resolveMvpProgram();
        this.resolveTileMultiBucketProgram = next.resolveTileMultiBucketProgram();
        this.resolveDirectFragMultiProgram = next.resolveDirectFragMultiProgram();
        System.arraycopy(next.resolveSingleBucketPrograms(), 0, this.resolveSingleBucketPrograms, 0, TextureArrayBucketManager.BUCKET_COUNT);
        System.arraycopy(next.resolveDirectSingleBucketPrograms(), 0, this.resolveDirectSingleBucketPrograms, 0, TextureArrayBucketManager.BUCKET_COUNT);
        System.arraycopy(next.resolveDirectFragSingleBucketPrograms(), 0, this.resolveDirectFragSingleBucketPrograms, 0, TextureArrayBucketManager.BUCKET_COUNT);
        this.compositeProgram = next.compositeProgram();
        this.skyLutProgram = next.skyLutProgram();
        this.volumetricCloudsProgram = next.volumetricCloudsProgram();
    }

    private static void deleteProgramIfValid(int programId) {
        if (programId > 0) {
            GL20C.glDeleteProgram(programId);
        }
    }

    private record ShaderPackPrograms(
        int resolveMvpProgram,
        int resolveTileMultiBucketProgram,
        int[] resolveSingleBucketPrograms,
        int[] resolveDirectSingleBucketPrograms,
        int resolveDirectFragMultiProgram,
        int[] resolveDirectFragSingleBucketPrograms,
        int compositeProgram,
        int skyLutProgram,
        int volumetricCloudsProgram
    ) {
    }

    public void setHiZCullingEnabled(boolean enabled) {
        this.hiZCullingEnabled = enabled;
        if (!enabled) {
            this.hasPrevHiZ = false;
            this.staticFrameStreak = 0;
        }
    }

    public boolean isHiZCullingEnabled() {
        return hiZCullingEnabled;
    }

    public void resetHiZHistory() {
        this.hasPrevHiZ = false;
        this.staticFrameStreak = 0;
    }

    public void setProfilingEnabled(boolean enabled) {
        profiler.setEnabled(enabled);
        this.gpuCounterReadbackEnabled = enabled;
        if (!enabled) {
            for (int i = 0; i < COUNTER_READBACK_SLOTS; i++) {
                counterReadbackPending[i] = false;
                if (counterReadbackFences[i] != 0L) {
                    GL32C.glDeleteSync(counterReadbackFences[i]);
                    counterReadbackFences[i] = 0L;
                }
            }
            lastOpaque2aDraws = 0;
            lastCutout2aDraws = 0;
            lastOpaque2bDraws = 0;
            lastCutout2bDraws = 0;
            lastTotalVisClusterCount = 0;
            lastPass2aVisCount = 0;
            lastPass2bVisCount = 0;
            lastDisoccludedCandCount = 0;
            lastVisibleOverflowCount = 0;
            lastEndHiZSkipped = false;
            lastCulledBackfaceCount = 0;
            lastPromotedLeafQuadCount = 0;
            lastTotalLeafQuadCount = 0;
            lastPass2aTotalPrims = 0;
            lastPass2bTotalPrims = 0;
            lastPass2aCutoutPrims = 0;
            lastPass2bCutoutPrims = 0;
            lastPass2bOpaquePrims = 0;
        }
    }

    public void setLeafSolidifyDistance(float meters) {
        this.leafSolidifyDistance = Float.isFinite(meters) ? Math.max(0.0f, meters) : DEFAULT_LEAF_SOLIDIFY_DISTANCE;
    }

    public float leafSolidifyDistance() {
        return leafSolidifyDistance;
    }

    public void setStochasticAlphaEnabled(boolean enabled) {
        this.stochasticAlphaEnabled = enabled;
    }

    public boolean isStochasticAlphaEnabled() {
        return stochasticAlphaEnabled;
    }

    public TextureArrayBucketManager textureArrayManager() {
        return textureArrayManager;
    }

    public BiomeColorMapManager biomeColorMap() {
        return biomeColorMap;
    }

    public void setTextureArraysEnabled(boolean enabled) {
        this.textureArraysEnabled = enabled;
    }

    public boolean isTextureArraysEnabled() {
        return textureArraysEnabled;
    }

    public void setBc7AllRes(boolean enabled) {
        textureArrayManager.setBc7AllRes(enabled);
    }

    public void setBcCompressionEnabled(boolean enabled) {
        textureArrayManager.setBcCompressionEnabled(enabled);
    }

    public void resetTextureArraysForReload() {
        ensureOpen();
        textureArrayManager.resetForReload();
        biomeColorMap.clearToWhite();
    }

    public int tileClassifyProgramId() {
        return tileClassifyProgram;
    }

    public int resolveTileMultiBucketProgramId() {
        return resolveTileMultiBucketProgram;
    }

    public int resolveSingleBucketProgramId(int bucket) {
        return resolveSingleBucketPrograms[bucket];
    }

    public GlBuffer tileDispatchIndirectBuffer() {
        return tileDispatchIndirectBuffer;
    }

    /**
     * Updates the GPU section visibility bitset from the caller's visibility predicate (zero heap allocations).
     */
    public void updateVisibleSections(SectionVisibilityPredicate predicate) {
        ensureOpen();
        if (predicate == null) {
            if (useSectionVisMask) {
                frameWorldDirty = true;
            }
            useSectionVisMask = false;
            lastVisibleSectionCount = sectionTable.loadedSectionCount();
            return;
        }
        ensureSectionVisCapacity();
        long byteLen = (long) sectionVisWordCapacity * 4L;
        MemoryUtil.memSet(sectionVisScratchPtr, 0, byteLen);
        int loadedCount = sectionTable.loadedSectionCount();
        int visCount = 0;
        for (int i = 0; i < loadedCount; i++) {
            int secId = sectionTable.loadedSectionIdAt(i);
            if (predicate.isSectionVisible(
                sectionTable.sectionCoordX(secId),
                sectionTable.sectionCoordY(secId),
                sectionTable.sectionCoordZ(secId)
            )) {
                int wordIdx = secId >>> 5;
                int bit = 1 << (secId & 31);
                long addr = sectionVisScratchPtr + (long) wordIdx * 4L;
                MemoryUtil.memPutInt(addr, MemoryUtil.memGetInt(addr) | bit);
                visCount++;
            }
        }
        boolean changed = !useSectionVisMask;
        if (!changed) {
            for (int w = 0; w < sectionVisWordCapacity; w++) {
                long off = (long) w * 4L;
                if (MemoryUtil.memGetInt(sectionVisScratchPtr + off) != MemoryUtil.memGetInt(sectionVisMirrorPtr + off)) {
                    changed = true;
                    break;
                }
            }
        }
        if (changed) {
            MemoryUtil.memCopy(sectionVisScratchPtr, sectionVisMirrorPtr, byteLen);
            sectionVisDirty = true;
            frameWorldDirty = true;
        }
        lastVisibleSectionCount = visCount;
        useSectionVisMask = true;
    }

    /**
     * Uploads Layer 1a {@code PackedAxisQuad} primitives for {@code sectionId} from off-heap memory.
     */
    public void uploadAxisQuads(int sectionId, long quadsPtr, int quadCount, boolean cutout) {
        uploadAxisQuads(sectionId, quadsPtr, quadCount, cutout, -1, false, 0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f);
    }

    /**
     * Uploads Layer 1a {@code PackedAxisQuad} primitives with optional directional bucket and leaf metadata.
     */
    public void uploadAxisQuads(
        int sectionId,
        long quadsPtr,
        int quadCount,
        boolean cutout,
        int faceDir,
        boolean leafCutout,
        float aabbMinX,
        float aabbMinY,
        float aabbMinZ,
        float aabbMaxX,
        float aabbMaxY,
        float aabbMaxZ
    ) {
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

        int baseQuadOffset = allocateQuadRange(LAYER_1A_AXIS, quadCount);
        long byteOffset = (long) baseQuadOffset * PackedAxisQuadLayout.SIZE_BYTES;
        long byteLength = (long) quadCount * PackedAxisQuadLayout.SIZE_BYTES;
        MemoryUtil.memCopy(quadsPtr, axisQuadMirrorPtr + byteOffset, byteLength);
        dirtyAxisQuadSpans.addSpan(baseQuadOffset, baseQuadOffset + quadCount);

        allocateClusters(
            sectionId,
            LAYER_1A_AXIS,
            baseQuadOffset,
            quadCount,
            cutout,
            faceDir,
            leafCutout,
            true,
            faceDir >= 0 && faceDir <= 5,
            aabbMinX,
            aabbMinY,
            aabbMinZ,
            aabbMaxX,
            aabbMaxY,
            aabbMaxZ
        );
    }

    /**
     * Uploads Layer 1b {@code SubVoxelQuad} primitives for {@code sectionId} from off-heap memory.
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

        int baseQuadOffset = allocateQuadRange(LAYER_1B_SUBVOXEL, quadCount);
        long byteOffset = (long) baseQuadOffset * SubVoxelQuadLayout.SIZE_BYTES;
        long byteLength = (long) quadCount * SubVoxelQuadLayout.SIZE_BYTES;
        MemoryUtil.memCopy(quadsPtr, subVoxelQuadMirrorPtr + byteOffset, byteLength);
        dirtySubVoxelQuadSpans.addSpan(baseQuadOffset, baseQuadOffset + quadCount);

        allocateClusters(
            sectionId,
            LAYER_1B_SUBVOXEL,
            baseQuadOffset,
            quadCount,
            cutout,
            -1,
            false,
            true,
            false,
            0.0f,
            0.0f,
            0.0f,
            16.0f,
            16.0f,
            16.0f
        );
    }

    /**
     * Queues a direct GPU-to-GPU DMA copy from {@link #workerStagingPool()} into the live Layer 1a/1b
     * quad SSBO and allocates {@code ClusterMeta} entries WITHOUT reading Write-Combining memory on CPU.
     */
    public void uploadQuadsFromWorkerStaging(
        int sectionId,
        int layerKind,
        boolean cutout,
        int stagedSlot,
        long stagedBufOffset,
        int quadCount
    ) {
        uploadQuadsFromWorkerStagingInternal(
            sectionId,
            layerKind,
            cutout,
            -1,
            false,
            stagedSlot,
            stagedBufOffset,
            quadCount,
            false,
            -1.0f,
            -1.0f,
            -1.0f,
            17.0f,
            17.0f,
            17.0f
        );
    }

    /**
     * Queues a direct GPU-to-GPU DMA copy from {@link #workerStagingPool()} with directional bucket
     * and leaf metadata plus tight section-local AABB bounds.
     */
    public void uploadQuadsFromWorkerStaging(
        int sectionId,
        int layerKind,
        boolean cutout,
        int faceDir,
        boolean leafCutout,
        int stagedSlot,
        long stagedBufOffset,
        int quadCount,
        float aabbMinX,
        float aabbMinY,
        float aabbMinZ,
        float aabbMaxX,
        float aabbMaxY,
        float aabbMaxZ
    ) {
        uploadQuadsFromWorkerStagingInternal(
            sectionId,
            layerKind,
            cutout,
            faceDir,
            leafCutout,
            stagedSlot,
            stagedBufOffset,
            quadCount,
            true,
            aabbMinX,
            aabbMinY,
            aabbMinZ,
            aabbMaxX,
            aabbMaxY,
            aabbMaxZ
        );
    }

    private void uploadQuadsFromWorkerStagingInternal(
        int sectionId,
        int layerKind,
        boolean cutout,
        int faceDir,
        boolean leafCutout,
        int stagedSlot,
        long stagedBufOffset,
        int quadCount,
        boolean hasExplicitAabb,
        float aabbMinX,
        float aabbMinY,
        float aabbMinZ,
        float aabbMaxX,
        float aabbMaxY,
        float aabbMaxZ
    ) {
        ensureOpen();
        if (quadCount <= 0) {
            return;
        }
        if (layerKind != LAYER_1A_AXIS && layerKind != LAYER_1B_SUBVOXEL) {
            throw new IllegalArgumentException("Unsupported layerKind: " + layerKind);
        }
        if (!sectionTable.isSectionLoaded(sectionId)) {
            throw new IllegalStateException("Section ID " + sectionId + " is not loaded");
        }
        if (stagedSlot < 0 || stagedSlot >= workerStagingPool.framesInFlight()) {
            throw new IllegalArgumentException("Invalid stagedSlot: " + stagedSlot);
        }

        int strideBytes = layerKind == LAYER_1A_AXIS ? PackedAxisQuadLayout.SIZE_BYTES : SubVoxelQuadLayout.SIZE_BYTES;
        long byteLength = (long) quadCount * strideBytes;
        if (stagedBufOffset < 0L || stagedBufOffset + byteLength > workerStagingPool.totalCapacityBytes()) {
            throw new IndexOutOfBoundsException(
                "Staged slice [" + stagedBufOffset + ", " + (stagedBufOffset + byteLength)
                    + ") exceeds WorkerStagingPool capacity " + workerStagingPool.totalCapacityBytes()
            );
        }

        int baseQuadOffset = allocateQuadRange(layerKind, quadCount);
        long dstByteOffset = (long) baseQuadOffset * strideBytes;
        queueWorkerStagingCopy(stagedSlot, layerKind, stagedBufOffset, dstByteOffset, byteLength);

        allocateClusters(
            sectionId,
            layerKind,
            baseQuadOffset,
            quadCount,
            cutout,
            faceDir,
            leafCutout,
            false,
            hasExplicitAabb,
            aabbMinX,
            aabbMinY,
            aabbMinZ,
            aabbMaxX,
            aabbMaxY,
            aabbMaxZ
        );
    }

    private int allocateQuadRange(int layerKind, int quadCount) {
        if (layerKind == LAYER_1A_AXIS) {
            int offset = axisQuadAllocator.allocate(quadCount);
            if (offset == RangeFreeListAllocator.INVALID_OFFSET) {
                growAxisQuadBuffer(quadCount);
                offset = axisQuadAllocator.allocate(quadCount);
                if (offset == RangeFreeListAllocator.INVALID_OFFSET) {
                    throw new IllegalStateException("AxisQuadBuffer allocation failed after resize for " + quadCount + " quads");
                }
            }
            return offset;
        }
        int offset = subVoxelQuadAllocator.allocate(quadCount);
        if (offset == RangeFreeListAllocator.INVALID_OFFSET) {
            growSubVoxelQuadBuffer(quadCount);
            offset = subVoxelQuadAllocator.allocate(quadCount);
            if (offset == RangeFreeListAllocator.INVALID_OFFSET) {
                throw new IllegalStateException("SubVoxelQuadBuffer allocation failed after resize for " + quadCount + " quads");
            }
        }
        return offset;
    }

    private void queueWorkerStagingCopy(int slot, int layerKind, long srcOffset, long dstOffset, long byteLength) {
        if (workerCopyCount >= workerCopySlots.length) {
            int newCap = workerCopySlots.length << 1;
            workerCopySlots = Arrays.copyOf(workerCopySlots, newCap);
            workerCopyLayerKinds = Arrays.copyOf(workerCopyLayerKinds, newCap);
            workerCopySrcOffsets = Arrays.copyOf(workerCopySrcOffsets, newCap);
            workerCopyDstOffsets = Arrays.copyOf(workerCopyDstOffsets, newCap);
            workerCopyByteLengths = Arrays.copyOf(workerCopyByteLengths, newCap);
        }
        int idx = workerCopyCount++;
        workerCopySlots[idx] = slot;
        workerCopyLayerKinds[idx] = layerKind;
        workerCopySrcOffsets[idx] = srcOffset;
        workerCopyDstOffsets[idx] = dstOffset;
        workerCopyByteLengths[idx] = byteLength;
    }

    /**
     * Performs up to {@code maxMoves} non-overlapping GPU-to-GPU {@code glCopyNamedBufferSubData}
     * relocations on idle frames to compact holes in {@code AxisQuadBuffer} and {@code SubVoxelQuadBuffer}.
     *
     * @return number of cluster geometry ranges relocated during this step.
     */
    public int defragIdleStep(int maxMoves) {
        ensureOpen();
        lastIdleDefragMoves = 0;
        if (defragExhausted || maxMoves <= 0 || clusterHighWaterMark <= 0) {
            return 0;
        }
        if (!axisQuadAllocator.hasHoles() && !subVoxelQuadAllocator.hasHoles()) {
            return 0;
        }

        int scanLimit = clusterHighWaterMark;
        if (defragScanCursor >= scanLimit) {
            defragScanCursor = 0;
        }

        int moves = 0;
        int scanned = 0;
        while (scanned < scanLimit && moves < maxMoves) {
            int clusterIdx = defragScanCursor;
            defragScanCursor = (clusterIdx + 1) % scanLimit;
            scanned++;
            defragScannedSinceMove++;

            if (clusterActiveFlags[clusterIdx]) {
                int layerKind = clusterLayerKinds[clusterIdx];
                RangeFreeListAllocator allocator = layerKind == LAYER_1A_AXIS ? axisQuadAllocator : subVoxelQuadAllocator;
                if (allocator.hasHoles()) {
                    int oldOff = clusterPrimOffsets[clusterIdx];
                    int count = clusterPrimCounts[clusterIdx];
                    if (count > 0) {
                        int newOff = allocator.tryRelocateNonOverlapping(oldOff, count);
                        if (newOff != RangeFreeListAllocator.INVALID_OFFSET) {
                            GlBuffer gpuBuf = layerKind == LAYER_1A_AXIS ? axisQuadBuffer : subVoxelQuadBuffer;
                            long stride = layerKind == LAYER_1A_AXIS ? PackedAxisQuadLayout.SIZE_BYTES : SubVoxelQuadLayout.SIZE_BYTES;
                            long oldByteOff = (long) oldOff * stride;
                            long newByteOff = (long) newOff * stride;
                            long byteLen = (long) count * stride;
                            GL45C.glCopyNamedBufferSubData(gpuBuf.id(), gpuBuf.id(), oldByteOff, newByteOff, byteLen);

                            clusterPrimOffsets[clusterIdx] = newOff;
                            MemoryUtil.memPutInt(
                                clusterMetaMirrorPtr + (long) clusterIdx * ClusterMetaLayout.SIZE_BYTES + ClusterMetaLayout.OFFSET_PRIMITIVE_OFFSET,
                                newOff
                            );
                            dirtyClusterSpans.addSpan(clusterIdx, clusterIdx + 1);
                            moves++;
                            defragMoveCount++;
                            defragScannedSinceMove = 0;
                            continue;
                        }
                    }
                }
            }

            if (defragScannedSinceMove >= clusterHighWaterMark) {
                defragExhausted = true;
                break;
            }
        }

        if (moves > 0) {
            GL42C.glMemoryBarrier(GL42C.GL_BUFFER_UPDATE_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        } else if (defragScannedSinceMove >= clusterHighWaterMark) {
            defragExhausted = true;
        }
        lastIdleDefragMoves = moves;
        return moves;
    }

    /**
     * Deactivates all uploaded clusters belonging to {@code sectionId} in O(k) via the per-section
     * cluster list, reclaims their GPU geometry & cluster slots, and marks only those cluster slots dirty for DMA.
     */
    public void removeSectionGeometry(int sectionId) {
        ensureOpen();
        if (sectionId <= SectionTableManager.UNLOADED_SECTION_ID) {
            return;
        }
        ensureSectionClusterHeadCapacity(sectionId);
        boolean freedQuadRange = false;
        for (int i = sectionFirstCluster[sectionId]; i >= 0; ) {
            int next = clusterNextInSection[i];
            clusterNextInSection[i] = -1;
            if (clusterActiveFlags[i]) {
                clusterActiveFlags[i] = false;
                int primOffset = clusterPrimOffsets[i];
                int primCount = clusterPrimCounts[i];
                boolean cutout = clusterCutoutFlags[i];
                boolean leafCutout = clusterLeafCutoutFlags[i];
                clusterLeafCutoutFlags[i] = false;
                if (clusterLayerKinds[i] == LAYER_1A_AXIS) {
                    axisQuadAllocator.free(primOffset, primCount);
                    if (cutout) {
                        cutoutAxisCount -= primCount;
                    } else {
                        opaqueAxisCount -= primCount;
                    }
                    if (leafCutout) {
                        leafCutoutAxisCount -= primCount;
                    }
                } else {
                    subVoxelQuadAllocator.free(primOffset, primCount);
                    if (cutout) {
                        cutoutSubVoxelCount -= primCount;
                    } else {
                        opaqueSubVoxelCount -= primCount;
                    }
                }
                if (primCount > 0) {
                    freedQuadRange = true;
                }
                MemoryUtil.memPutInt(
                    clusterMetaMirrorPtr + (long) i * ClusterMetaLayout.SIZE_BYTES + ClusterMetaLayout.OFFSET_LAYER_AND_FLAGS,
                    0
                );
                dirtyClusterSpans.addSpan(i, i + 1);
                clusterSlotAllocator.free(i);
            }
            i = next;
        }
        sectionFirstCluster[sectionId] = -1;
        if (freedQuadRange) {
            defragExhausted = false;
            defragScannedSinceMove = 0;
        }
        while (clusterHighWaterMark > 0 && !clusterActiveFlags[clusterHighWaterMark - 1]) {
            clusterHighWaterMark--;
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

        long renderFrameStartNs = System.nanoTime();
        long defragOrResizeNs = 0L;
        int resizesBeforeFrame = bufferResizeCount;

        if (width != graphWidth || height != graphHeight) {
            long t0 = System.nanoTime();
            rebuildGraphForResolution(width, height);
            defragOrResizeNs += System.nanoTime() - t0;
        }

        this.activeVanillaFboId = vanillaFboId;
        this.activeWidth = width;
        this.activeHeight = height;
        this.activeBlockAtlasTexId = blockAtlasTexId;

        if (sectionTable.sectionInfoBufferBytes() > sectionTableBuffer.sizeBytes()) {
            long t0 = System.nanoTime();
            sectionTableBuffer = growGpuBuffer(sectionTableBuffer, sectionTable.sectionInfoBufferBytes(), "sectionTableBuffer");
            voxelMaskManager.ensureCapacity(sectionTable.maxSections());
            long maskBytes = voxelMaskManager.totalBufferBytes();
            if (maskBytes > voxelSolidMaskBuffer.sizeBytes()) {
                voxelSolidMaskBuffer = growGpuBuffer(voxelSolidMaskBuffer, maskBytes, "voxelSolidMaskBuffer");
                voxelApproxMaskBuffer = growGpuBuffer(voxelApproxMaskBuffer, maskBytes, "voxelApproxMaskBuffer");
            }
            defragOrResizeNs += System.nanoTime() - t0;
        }
        if (lightPool.bufferBytes() > sparseLightPoolBuffer.sizeBytes()) {
            long t0 = System.nanoTime();
            sparseLightPoolBuffer = growGpuBuffer(sparseLightPoolBuffer, lightPool.bufferBytes(), "sparseLightPoolBuffer");
            defragOrResizeNs += System.nanoTime() - t0;
        }
        if (materialRegistry.bufferBytes() > materialTableBuffer.sizeBytes()) {
            long t0 = System.nanoTime();
            materialTableBuffer = growGpuBuffer(materialTableBuffer, materialRegistry.bufferBytes(), "materialTableBuffer");
            defragOrResizeNs += System.nanoTime() - t0;
        }
        if (useSectionVisMask) {
            long t0 = System.nanoTime();
            ensureSectionVisCapacity();
            defragOrResizeNs += System.nanoTime() - t0;
        } else {
            lastVisibleSectionCount = sectionTable.loadedSectionCount();
        }
        {
            long t0 = System.nanoTime();
            ensureTileListCapacity(width, height);
            defragOrResizeNs += System.nanoTime() - t0;
        }

        if (gpuCounterReadbackEnabled) {
            pollCounterReadbackRing();
        }
        reclaimRetiredStagingRings();

        profiler.beginFrame();
        int subUploadDefragHandle = profiler.beginPass(SUB_UPLOAD_DEFRAG);
        boolean subUploadDefragEnded = false;
        try {
            if (!defragExhausted
                && dirtyAxisQuadSpans.isEmpty()
                && dirtySubVoxelQuadSpans.isEmpty()
                && dirtyClusterSpans.isEmpty()
                && workerCopyCount == 0
                && (axisQuadAllocator.freeSegmentCount() > 1 || subVoxelQuadAllocator.freeSegmentCount() > 1
                    || axisQuadAllocator.hasHoles() || subVoxelQuadAllocator.hasHoles())) {
                long t0 = System.nanoTime();
                defragIdleStep(DEFAULT_IDLE_DEFRAG_MAX_MOVES);
                defragOrResizeNs += System.nanoTime() - t0;
            } else {
                lastIdleDefragMoves = 0;
            }

            {
                long t0 = System.nanoTime();
                ensureStagingRingCapacity();
                defragOrResizeNs += System.nanoTime() - t0;
            }

            stagingRing.beginFrame();

            boolean restorePrologueUnpack = !fastStateGuard;
            if (restorePrologueUnpack) {
                prologueUnpackSnapshot.capture();
            }
            try {
                // Pass 1 (Frame Prologue): Reset pixel unpack state, invalidate transient scratch SSBOs, clear Indirect/Count, and run dirty DMA uploads
                GlPixelUnpackState.restoreDefaultUnpackState();
                visibleClusterBuffer.invalidateData();
                disoccludedCandidatesBuffer.invalidateData();
                workQueueBuffer.invalidateData();
                compactedPrimBuffer.invalidateData();
                drawIndirectBuffer.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
                indirectCountBuffer.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
                this.activeDirectSingleBucket = resolveDirectSingleBucket();
                if (!isFusedResolveActive() && this.activeDirectSingleBucket < 0) {
                    tileListBuffer.invalidateData();
                    tileDispatchIndirectBuffer.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
                }
                biomeColorMap.flushDirtyUploads();

                long dmaBytes = 0L;
                stagingRing.allocate(FrameUboLayout.SIZE_BYTES, FrameUboLayout.ALIGNMENT, stagingAlloc);
                externalFrameState.writeToFrameUbo(stagingAlloc.writePtr);
                dmaTransfer.queueCopy(stagingAlloc.bufferOffset, frameUboBuffer, 0L, FrameUboLayout.SIZE_BYTES);
                dmaBytes += FrameUboLayout.SIZE_BYTES;

                boolean customSky = isCustomSkyActive();
                boolean clipmapActive = voxelClipmapsEnabled
                    && voxelClipmapCache.isEffectivelyEnabled()
                    && voxelClipmapCache.activeColumnCount() > 0;
                float skyWriteMode = customSky ? (taauDrsEnabled ? 2.0f : 1.0f) : (clipmapActive ? 0.25f : 0.0f);
                environmentState.setFeatureFlags(
                    skyWriteMode,
                    clusteredLightsEnabled ? 1.0f : 0.0f,
                    hybridShadowsEnabled ? 1.0f : 0.0f,
                    translucentPassEnabled ? 1.0f : 0.0f
                );
                stagingRing.allocate(EnvironmentUboLayout.SIZE_BYTES, EnvironmentUboLayout.ALIGNMENT, stagingAlloc);
                environmentState.writeToEnvironmentUbo(stagingAlloc.writePtr);
                dmaTransfer.queueCopy(stagingAlloc.bufferOffset, environmentUboBuffer, 0L, EnvironmentUboLayout.SIZE_BYTES);
                dmaBytes += EnvironmentUboLayout.SIZE_BYTES;

                int dirtySecCount = sectionTable.queueDirtyUploads(stagingRing, dmaTransfer, sectionTableBuffer);
                dmaBytes += (long) dirtySecCount * SectionInfoLayout.SIZE_BYTES;
                int dirtyGridCells = sectionTable.syncDirtyGridCellsToTexture(sectionGridTex);
                dmaBytes += (long) dirtyGridCells * 4L;
                dmaBytes += lightPool.queueDirtyUploads(stagingRing, dmaTransfer, sparseLightPoolBuffer);
                int dirtyMatCount = materialRegistry.queueDirtyUploads(stagingRing, dmaTransfer, materialTableBuffer);
                dmaBytes += (long) dirtyMatCount * MaterialEntryLayout.SIZE_BYTES;
                dmaBytes += voxelMaskManager.queueDirtyUploads(
                    stagingRing, dmaTransfer, voxelSolidMaskBuffer, voxelApproxMaskBuffer, stagingAlloc
                );
                if (clusteredLightsEnabled || clusteredLightManager.lightCount() > 0) {
                    dmaBytes += clusteredLightManager.queueDirtyUpload(
                        stagingRing, dmaTransfer, lightClusterBuffer, stagingAlloc
                    );
                }
                if (hybridShadowsEnabled) {
                    boolean redrawSm = shadowCascadeState.updateForFrame(
                        externalFrameState,
                        shadowMapRes,
                        shadowGeoDirty
                    );
                    this.lastShadowMapRedrawn = redrawSm;
                    stagingRing.allocate(SHADOW_UBO_BYTES, 16, stagingAlloc);
                    float[] smMat = shadowCascadeState.lightViewProj16();
                    for (int i = 0; i < 16; i++) {
                        MemoryUtil.memPutFloat(stagingAlloc.writePtr + ((long) i << 2), smMat[i]);
                    }
                    MemoryUtil.memPutFloat(stagingAlloc.writePtr + 64L, leafShadowDensity);
                    MemoryUtil.memPutFloat(stagingAlloc.writePtr + 68L, shadowCascadeState.orthoHalfExtent());
                    MemoryUtil.memPutFloat(stagingAlloc.writePtr + 72L, 0.0f);
                    MemoryUtil.memPutFloat(stagingAlloc.writePtr + 76L, 0.0f);
                    dmaTransfer.queueCopy(stagingAlloc.bufferOffset, shadowUboBuffer, 0L, SHADOW_UBO_BYTES);
                    dmaBytes += SHADOW_UBO_BYTES;
                } else {
                    this.lastShadowMapRedrawn = false;
                }

                if (useSectionVisMask && sectionVisDirty) {
                    long visBytes = (long) sectionVisWordCapacity * 4L;
                    stageAndQueue(sectionVisMirrorPtr, sectionVisBitsetBuffer, 0L, visBytes, 4);
                    dmaBytes += visBytes;
                    sectionVisDirty = false;
                }

                if (translucentPassEnabled && translucentManager.countQuads() > 0 && translucentManager.isDirty()) {
                    long req = translucentManager.requiredBufferBytes();
                    if (req > translucentQuadBuffer.sizeBytes()) {
                        translucentQuadBuffer = growGpuBuffer(translucentQuadBuffer, req, "translucentQuadBuffer");
                    }
                    dmaBytes += translucentManager.syncPackedBucketsToGpu(
                        stagingRing, dmaTransfer, translucentQuadBuffer, stagingAlloc, translucentBucketOffsets, translucentBucketCounts
                    );
                }
                if (layer2Enabled && layer2Manager.instanceCount() > 0) {
                    if (layer2Manager.requiredVertexBytes() > layer2VertexBuffer.sizeBytes()) {
                        layer2VertexBuffer = growGpuBuffer(layer2VertexBuffer, layer2Manager.requiredVertexBytes(), "layer2VertexBuffer");
                    }
                    if (layer2Manager.requiredMeshletBytes() > layer2MeshletBuffer.sizeBytes()) {
                        layer2MeshletBuffer = growGpuBuffer(layer2MeshletBuffer, layer2Manager.requiredMeshletBytes(), "layer2MeshletBuffer");
                    }
                    if (layer2Manager.requiredPoseBytes() > layer2PoseBuffer.sizeBytes()) {
                        layer2PoseBuffer = growGpuBuffer(layer2PoseBuffer, layer2Manager.requiredPoseBytes(), "layer2PoseBuffer");
                    }
                    if (layer2Manager.requiredKineticBytes() > layer2KineticBuffer.sizeBytes()) {
                        layer2KineticBuffer = growGpuBuffer(layer2KineticBuffer, layer2Manager.requiredKineticBytes(), "layer2KineticBuffer");
                    }
                    if (layer2Manager.requiredInstanceBytes() > layer2InstanceBuffer.sizeBytes()) {
                        layer2InstanceBuffer = growGpuBuffer(layer2InstanceBuffer, layer2Manager.requiredInstanceBytes(), "layer2InstanceBuffer");
                    }
                    long neededIndirect = (long) layer2Manager.instanceCount() * 16L;
                    if (neededIndirect > layer2IndirectBuffer.sizeBytes()) {
                        layer2IndirectBuffer = growGpuBuffer(layer2IndirectBuffer, neededIndirect, "layer2IndirectBuffer");
                    }
                    long neededCounter = (long) (layer2Manager.instanceCount() + 1) * 4L;
                    if (neededCounter > layer2VisibleCounterBuffer.sizeBytes()) {
                        layer2VisibleCounterBuffer = growGpuBuffer(layer2VisibleCounterBuffer, neededCounter, "layer2VisibleCounterBuffer");
                    }
                    dmaBytes += layer2Manager.syncToGpu(
                        stagingRing,
                        dmaTransfer,
                        layer2VertexBuffer,
                        layer2MeshletBuffer,
                        layer2PoseBuffer,
                        layer2KineticBuffer,
                        layer2InstanceBuffer,
                        stagingAlloc
                    );
                }
                if (layer2Enabled && layer3DynamicRing.vertexCount() > 0) {
                    if (layer3DynamicRing.requiredBufferBytes() > layer3VertexBuffer.sizeBytes()) {
                        layer3VertexBuffer = growGpuBuffer(layer3VertexBuffer, layer3DynamicRing.requiredBufferBytes(), "layer3VertexBuffer");
                    }
                    dmaBytes += layer3DynamicRing.syncToGpu(stagingRing, dmaTransfer, layer3VertexBuffer, stagingAlloc);
                }
                if (gpuParticlesEnabled) {
                    if (gpuParticles.consumeResetRequested()) {
                        particleBuffer.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
                    }
                    dmaBytes += gpuParticles.queueSpawnsToGpu(stagingRing, dmaTransfer, particleBuffer, stagingAlloc);
                }
                if (msdfTextEnabled && msdfTextRenderer.glyphCount() > 0) {
                    if (msdfTextRenderer.requiredBufferBytes() > msdfGlyphBuffer.sizeBytes()) {
                        msdfGlyphBuffer = growGpuBuffer(msdfGlyphBuffer, msdfTextRenderer.requiredBufferBytes(), "msdfGlyphBuffer");
                    }
                    dmaBytes += msdfTextRenderer.syncToGpu(stagingRing, dmaTransfer, msdfGlyphBuffer, stagingAlloc);
                }
                if (voxelClipmapsEnabled && voxelClipmapCache.isEffectivelyEnabled()) {
                    voxelClipmapCache.drainBackgroundGenerationQueue(4);
                    dmaBytes += voxelClipmapCache.queueActiveColumnsUpload(
                        stagingRing, dmaTransfer, clipmapColumnBuffer, stagingAlloc
                    );
                }

                dmaBytes += queueDirtyGeometryUploads();

                // Execute any previously-flushed copies targeting the incoming slot before rotating workers into it,
                // then rotate & flush the retiring worker staging slot ONCE, then execute remaining worker DMA copies.
                int incomingWorkerSlot = workerStagingPool.peekNextSlot();
                int workerCopied = 0;
                if (workerCopyCount > 0) {
                    boolean copiedIncoming = false;
                    for (int i = 0; i < workerCopyCount; i++) {
                        if (workerCopySlots[i] == incomingWorkerSlot) {
                            dmaBytes += copyWorkerStagingSlice(i);
                            workerCopied++;
                            copiedIncoming = true;
                        }
                    }
                    if (copiedIncoming) {
                        workerStagingPool.markSlotSubmitted(incomingWorkerSlot);
                    }
                }

                WorkerStagingPool.FlushedSlot flushedWorkerSlot = workerStagingPool.rotateAndFlushActiveSlot();
                while (workerStagingPool.pollCompletion() != null) {
                    // Drain worker completion tokens each frame so completionQueue never grows unboundedly.
                }
                int copiedWorkerSlotMask = flushedWorkerSlot.flushed ? (1 << flushedWorkerSlot.slot) : 0;
                if (workerCopyCount > 0) {
                    for (int i = 0; i < workerCopyCount; i++) {
                        int slot = workerCopySlots[i];
                        if (slot != incomingWorkerSlot) {
                            dmaBytes += copyWorkerStagingSlice(i);
                            workerCopied++;
                            copiedWorkerSlotMask |= (1 << slot);
                        }
                    }
                    workerCopyCount = 0;
                }
                int framesInFlight = workerStagingPool.framesInFlight();
                for (int s = 0; s < framesInFlight; s++) {
                    if ((copiedWorkerSlotMask & (1 << s)) != 0) {
                        workerStagingPool.markSlotSubmitted(s);
                    }
                }

                this.lastFrameDmaBytes = dmaBytes;

                int copiedCount = dmaTransfer.executePrologueCopies();
                if (copiedCount > 0 || workerCopied > 0 || lastIdleDefragMoves > 0 || dirtyGridCells > 0) {
                    GL42C.glMemoryBarrier(
                        GL42C.GL_UNIFORM_BARRIER_BIT
                            | GL42C.GL_BUFFER_UPDATE_BARRIER_BIT
                            | GL43C.GL_SHADER_STORAGE_BARRIER_BIT
                            | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT
                    );
                }

                boolean worldDirty = frameWorldDirty
                    || dmaBytes > (FrameUboLayout.SIZE_BYTES + EnvironmentUboLayout.SIZE_BYTES)
                    || workerCopied > 0
                    || lastIdleDefragMoves > 0
                    || dirtyGridCells > 0;
                boolean cameraChanged = isCameraChanged(externalFrameState);
                if (cameraChanged || worldDirty || !hasPrevHiZ || !hiZCullingEnabled) {
                    staticFrameStreak = 0;
                } else {
                    staticFrameStreak++;
                }
                snapshotStaticCameraState(externalFrameState);
                frameWorldDirty = false;
                currentFrameStaticHiZValid = (staticFrameStreak >= 2 && hasPrevHiZ && hiZCullingEnabled);

                profiler.endPass(subUploadDefragHandle);
                subUploadDefragEnded = true;

                if (restorePrologueUnpack) {
                    prologueUnpackSnapshot.restore();
                    restorePrologueUnpack = false;
                }

                if (fastStateGuard) {
                    stateGuard.enterKnownVanillaState(tracker, vanillaFboId, width, height);
                } else {
                    stateGuard.capture(tracker);
                }
                try {
                    tracker.bindUboBase(0, frameUboBuffer.id());
                    tracker.bindUboBase(2, environmentUboBuffer.id());
                    graphExecutor.executeFrame(profiler);
                } finally {
                    stateGuard.restore(tracker);
                }
            } finally {
                if (restorePrologueUnpack) {
                    prologueUnpackSnapshot.restore();
                }
            }
        } finally {
            if (!subUploadDefragEnded) {
                profiler.endPass(subUploadDefragHandle);
            }
        }

        // Swap prevHiZ <-> currHiZ at frame end (currHiZ becomes next frame's prevHiZ)
        GlTexture2D tmpHiZ = prevHiZTex;
        prevHiZTex = currHiZTex;
        currHiZTex = tmpHiZ;
        int[] tmpHiZViews = prevHiZLevelViews;
        prevHiZLevelViews = currHiZLevelViews;
        currHiZLevelViews = tmpHiZViews;
        hasPrevHiZ = hiZCullingEnabled;

        if (cloudHistoryPrevTex != null && cloudHistoryCurrTex != null) {
            GlTexture2D tmpCloud = cloudHistoryPrevTex;
            cloudHistoryPrevTex = cloudHistoryCurrTex;
            cloudHistoryCurrTex = tmpCloud;
        }
        if (taauHistoryPrevTex != null && taauHistoryCurrTex != null) {
            GlTexture2D tmpTaau = taauHistoryPrevTex;
            taauHistoryPrevTex = taauHistoryCurrTex;
            taauHistoryCurrTex = tmpTaau;
        }
        if (lumenGiHistoryPrevTex != null && lumenGiHistoryCurrTex != null) {
            GlTexture2D tmpGi = lumenGiHistoryPrevTex;
            lumenGiHistoryPrevTex = lumenGiHistoryCurrTex;
            lumenGiHistoryCurrTex = tmpGi;
        }
        if (lumenFroxelPrevTex != null && lumenFroxelCurrTex != null) {
            GlTexture3D tmpFroxel = lumenFroxelPrevTex;
            lumenFroxelPrevTex = lumenFroxelCurrTex;
            lumenFroxelCurrTex = tmpFroxel;
        }

        if (gpuCounterReadbackEnabled) {
            queueCounterReadback();
        }

        stagingRing.endFrame();
        profiler.endFrame();

        long fenceWaitNs = stagingRing.consumeFenceWaitNs() + workerStagingPool.consumeFenceWaitNs();
        this.lastDefragOrResizeNs = defragOrResizeNs;
        this.lastFenceWaitNs = fenceWaitNs;
        this.lastFrameResizes = bufferResizeCount - resizesBeforeFrame;
        long totalFrameNs = System.nanoTime() - renderFrameStartNs;
        this.lastGpuDispatchNs = Math.max(0L, totalFrameNs - defragOrResizeNs - fenceWaitNs);
    }

    /**
     * Polls completed slots in the 3-slot GPU counter readback ring strictly non-blockingly ({@code timeout = 0L}).
     *
     * @return number of signaled slots harvested.
     */
    public int pollCounterReadback() {
        ensureOpen();
        return pollCounterReadbackRing();
    }

    private int pollCounterReadbackRing() {
        int harvested = 0;
        for (int offset = 0; offset < COUNTER_READBACK_SLOTS; offset++) {
            int slot = (counterReadbackWriteSlot + offset) % COUNTER_READBACK_SLOTS;
            if (!counterReadbackPending[slot]) {
                continue;
            }
            long fence = counterReadbackFences[slot];
            if (fence == 0L) {
                counterReadbackPending[slot] = false;
                continue;
            }
            int status = GL32C.glClientWaitSync(fence, 0, 0L);
            if (status == GL32C.GL_ALREADY_SIGNALED || status == GL32C.GL_CONDITION_SATISFIED) {
                GL32C.glDeleteSync(fence);
                counterReadbackFences[slot] = 0L;
                counterReadbackPending[slot] = false;

                long mappedPtr = counterReadbackMappedPtrs[slot];
                lastOpaque2aDraws = MemoryUtil.memGetInt(mappedPtr);
                lastCutout2aDraws = MemoryUtil.memGetInt(mappedPtr + 4L);
                lastOpaque2bDraws = MemoryUtil.memGetInt(mappedPtr + 8L);
                lastCutout2bDraws = MemoryUtil.memGetInt(mappedPtr + 12L);
                lastTotalVisClusterCount = MemoryUtil.memGetInt(mappedPtr + 16L);
                lastPass2aVisCount = MemoryUtil.memGetInt(mappedPtr + 20L);
                lastPass2bVisCount = MemoryUtil.memGetInt(mappedPtr + 24L);
                lastDisoccludedCandCount = MemoryUtil.memGetInt(mappedPtr + 28L);
                lastVisibleOverflowCount = MemoryUtil.memGetInt(mappedPtr + 32L);
                lastCulledBackfaceCount = MemoryUtil.memGetInt(mappedPtr + 36L);
                lastPromotedLeafQuadCount = MemoryUtil.memGetInt(mappedPtr + 40L);
                lastTotalLeafQuadCount = MemoryUtil.memGetInt(mappedPtr + 44L);
                lastPass2aTotalPrims = MemoryUtil.memGetInt(mappedPtr + 48L);
                lastPass2bTotalPrims = MemoryUtil.memGetInt(mappedPtr + 52L);
                lastPass2aCutoutPrims = MemoryUtil.memGetInt(mappedPtr + 56L);
                lastPass2bCutoutPrims = MemoryUtil.memGetInt(mappedPtr + 60L);
                lastPass2bOpaquePrims = MemoryUtil.memGetInt(mappedPtr + 64L);
                lastEndHiZSkipped = MemoryUtil.memGetInt(mappedPtr + 68L) != 0;
                harvested++;

                if (lastVisibleOverflowCount > 0) {
                    GL43C.glDebugMessageInsert(
                        GL43C.GL_DEBUG_SOURCE_APPLICATION,
                        GL43C.GL_DEBUG_TYPE_PERFORMANCE,
                        0x2C01,
                        GL43C.GL_DEBUG_SEVERITY_NOTIFICATION,
                        "VisibleClusterBuffer exceeded 2^24/capacity guard; dropped "
                            + lastVisibleOverflowCount + " excess cluster(s)"
                    );
                }
            } else if (status == GL32C.GL_WAIT_FAILED) {
                GL32C.glDeleteSync(fence);
                counterReadbackFences[slot] = 0L;
                counterReadbackPending[slot] = false;
            }
        }
        return harvested;
    }

    private void queueCounterReadback() {
        int slot = counterReadbackWriteSlot;
        if (counterReadbackPending[slot]) {
            return;
        }
        GL42C.glMemoryBarrier(GL42C.GL_BUFFER_UPDATE_BARRIER_BIT);
        GL45C.glCopyNamedBufferSubData(
            indirectCountBuffer.id(),
            counterReadbackRing[slot].id(),
            0L,
            0L,
            COUNTER_READBACK_BYTES
        );
        GL42C.glMemoryBarrier(GL44C.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT);
        if (counterReadbackFences[slot] != 0L) {
            GL32C.glDeleteSync(counterReadbackFences[slot]);
        }
        counterReadbackFences[slot] = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        counterReadbackPending[slot] = true;
        counterReadbackWriteSlot = (slot + 1) % COUNTER_READBACK_SLOTS;
    }

    private void executePass2aCull(RenderGraphExecutor.PassContext ctx) {
        if (clusterHighWaterMark <= 0) {
            return;
        }
        tracker.useProgram(pass2aCullProgram);
        tracker.bindTextureUnit(0, prevHiZTex.id());
        tracker.bindSampler(0, nearestMipmapNearestClampSampler.id());
        bindSsboRange7(
            sectionTableBuffer.id(),
            clusterMetaBuffer.id(),
            visibleClusterBuffer.id(),
            disoccludedCandidatesBuffer.id(),
            sectionVisBitsetBuffer.id(),
            workQueueBuffer.id(),
            indirectCountBuffer.id()
        );

        int hiZFlags = (hiZCullingEnabled ? 1 : 0) | (hasPrevHiZ ? 2 : 0);
        GL41C.glProgramUniform4ui(
            pass2aCullProgram,
            0,
            clusterHighWaterMark,
            useSectionVisMask ? 1 : 0,
            clusterCapacity,
            hiZFlags
        );
        GL41C.glProgramUniform1f(pass2aCullProgram, 1, leafSolidifyDistance);

        int groups = (clusterHighWaterMark + 63) >>> 6;
        GL43C.glDispatchCompute(groups, 1, 1);
    }

    private void executePass2aCompact(RenderGraphExecutor.PassContext ctx) {
        runCompactionSequence(0);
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

        boolean hasOpaqueAxisBucket = opaqueAxisCount > 0 || leafCutoutAxisCount > 0;
        if (!hasOpaqueAxisBucket && opaqueSubVoxelCount == 0) {
            return;
        }

        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(vbufferOpaqueProgram);
        bindSsboRange6(
            sectionTableBuffer.id(),
            visibleClusterBuffer.id(),
            compactedPrimBuffer.id(),
            axisQuadBuffer.id(),
            subVoxelQuadBuffer.id(),
            clusterMetaBuffer.id()
        );
        GL41C.glProgramUniform1ui(vbufferOpaqueProgram, 0, 0);

        validateIndirectMultiDraw(
            drawIndirectBuffer,
            CMD_OFFSET_OPAQUE_2A,
            indirectCountBuffer,
            CNT_OFFSET_OPAQUE_2A,
            16,
            DRAW_INDIRECT_COMMAND_STRIDE
        );
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, drawIndirectBuffer.id());
        GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, indirectCountBuffer.id());
        try {
            GL46C.glMultiDrawArraysIndirectCount(
                GL11C.GL_TRIANGLES,
                CMD_OFFSET_OPAQUE_2A,
                CNT_OFFSET_OPAQUE_2A,
                16,
                DRAW_INDIRECT_COMMAND_STRIDE
            );
        } finally {
            GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, 0);
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
        }
    }

    private void executePass2bHiZ(RenderGraphExecutor.PassContext ctx) {
        if (!hiZCullingEnabled || clusterHighWaterMark <= 0 || currentFrameStaticHiZValid) {
            return;
        }
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        buildHiZPyramid(
            depthTex,
            currHiZTex,
            currHiZLevelViews,
            CMD_OFFSET_PASS2B_HIZ_SPD_DISPATCH_BASE
        );
        GL42C.glMemoryBarrier(
            GL42C.GL_TEXTURE_FETCH_BARRIER_BIT
                | GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                | GL42C.GL_FRAMEBUFFER_BARRIER_BIT
        );
    }

    private void executePass2bCull(RenderGraphExecutor.PassContext ctx) {
        if (clusterHighWaterMark <= 0) {
            return;
        }
        tracker.useProgram(pass2bCullProgram);
        tracker.bindTextureUnit(0, currHiZTex.id());
        tracker.bindSampler(0, nearestMipmapNearestClampSampler.id());
        bindSsboRange6(
            sectionTableBuffer.id(),
            clusterMetaBuffer.id(),
            disoccludedCandidatesBuffer.id(),
            visibleClusterBuffer.id(),
            workQueueBuffer.id(),
            indirectCountBuffer.id()
        );

        GL41C.glProgramUniform2ui(pass2bCullProgram, 0, clusterCapacity, hiZCullingEnabled ? 1 : 0);
        GL41C.glProgramUniform1f(pass2bCullProgram, 1, leafSolidifyDistance);

        validateIndirectDispatch(drawIndirectBuffer, CMD_OFFSET_PASS2B_CULL_DISPATCH);
        GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, drawIndirectBuffer.id());
        try {
            GL43C.glDispatchComputeIndirect(CMD_OFFSET_PASS2B_CULL_DISPATCH);
        } finally {
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, 0);
        }
    }

    private void executePass2bCompact(RenderGraphExecutor.PassContext ctx) {
        runCompactionSequence(1);
    }

    private void executePass3aOpaque2b(RenderGraphExecutor.PassContext ctx) {
        if (clusterHighWaterMark <= 0 || currentFrameStaticHiZValid) {
            return;
        }
        if (opaqueAxisCount == 0 && leafCutoutAxisCount == 0 && opaqueSubVoxelCount == 0) {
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
        tracker.setCullFace(true);
        GL11C.glCullFace(GL11C.GL_BACK);
        GL11C.glFrontFace(GL11C.GL_CCW);

        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(vbufferOpaqueProgram);
        bindSsboRange6(
            sectionTableBuffer.id(),
            visibleClusterBuffer.id(),
            compactedPrimBuffer.id(),
            axisQuadBuffer.id(),
            subVoxelQuadBuffer.id(),
            clusterMetaBuffer.id()
        );
        GL41C.glProgramUniform1ui(vbufferOpaqueProgram, 0, 0);

        validateIndirectMultiDraw(
            drawIndirectBuffer,
            CMD_OFFSET_OPAQUE_2B,
            indirectCountBuffer,
            CNT_OFFSET_OPAQUE_2B,
            16,
            DRAW_INDIRECT_COMMAND_STRIDE
        );
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, drawIndirectBuffer.id());
        GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, indirectCountBuffer.id());
        try {
            GL46C.glMultiDrawArraysIndirectCount(
                GL11C.GL_TRIANGLES,
                CMD_OFFSET_OPAQUE_2B,
                CNT_OFFSET_OPAQUE_2B,
                16,
                DRAW_INDIRECT_COMMAND_STRIDE
            );
        } finally {
            GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, 0);
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
        }
    }

    private void executePass3bCutout(RenderGraphExecutor.PassContext ctx) {
        if (clusterHighWaterMark <= 0 || (cutoutAxisCount == 0 && cutoutSubVoxelCount == 0)) {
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
        tracker.bindSampler(0, 0);
        int bucketTexCount = TextureArrayBucketManager.BUCKET_COUNT;
        int bucketSamplerId = nearestMipmapLinearClampSampler.id();
        for (int b = 0; b < bucketTexCount; b++) {
            texBindScratch[b] = textureArrayManager.bucketTextureId(b);
            samplerBindScratch[b] = bucketSamplerId;
        }
        tracker.bindTextureUnits(1, texBindScratch, bucketTexCount);
        tracker.bindSamplers(1, samplerBindScratch, bucketTexCount);
        bindSsboRange7(
            sectionTableBuffer.id(),
            visibleClusterBuffer.id(),
            compactedPrimBuffer.id(),
            axisQuadBuffer.id(),
            subVoxelQuadBuffer.id(),
            clusterMetaBuffer.id(),
            materialTableBuffer.id()
        );
        GL41C.glProgramUniform1ui(vbufferCutoutProgram, 0, 0);
        GL41C.glProgramUniform1ui(vbufferCutoutProgram, 2, stochasticAlphaEnabled ? 1 : 0);

        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, drawIndirectBuffer.id());
        GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, indirectCountBuffer.id());
        try {
            int p3b1Handle = profiler.beginPass(SUB_P3B_1);
            try {
                if (cutoutAxisCount > 0) {
                    tracker.setCullFace(true);
                    GL11C.glCullFace(GL11C.GL_BACK);
                    GL11C.glFrontFace(GL11C.GL_CCW);
                    validateIndirectMultiDraw(
                        drawIndirectBuffer,
                        CMD_OFFSET_CUTOUT_1A_2A,
                        indirectCountBuffer,
                        CNT_OFFSET_CUTOUT_1A_2A,
                        4,
                        DRAW_INDIRECT_COMMAND_STRIDE
                    );
                    GL46C.glMultiDrawArraysIndirectCount(
                        GL11C.GL_TRIANGLES,
                        CMD_OFFSET_CUTOUT_1A_2A,
                        CNT_OFFSET_CUTOUT_1A_2A,
                        4,
                        DRAW_INDIRECT_COMMAND_STRIDE
                    );
                }
                if (cutoutSubVoxelCount > 0) {
                    tracker.setCullFace(false);
                    validateIndirectMultiDraw(
                        drawIndirectBuffer,
                        CMD_OFFSET_CUTOUT_1B_2A,
                        indirectCountBuffer,
                        CNT_OFFSET_CUTOUT_1B_2A,
                        4,
                        DRAW_INDIRECT_COMMAND_STRIDE
                    );
                    GL46C.glMultiDrawArraysIndirectCount(
                        GL11C.GL_TRIANGLES,
                        CMD_OFFSET_CUTOUT_1B_2A,
                        CNT_OFFSET_CUTOUT_1B_2A,
                        4,
                        DRAW_INDIRECT_COMMAND_STRIDE
                    );
                }
            } finally {
                profiler.endPass(p3b1Handle);
            }

            if (!currentFrameStaticHiZValid) {
                int p3b2Handle = profiler.beginPass(SUB_P3B_2);
                try {
                    if (cutoutAxisCount > 0) {
                        tracker.setCullFace(true);
                        GL11C.glCullFace(GL11C.GL_BACK);
                        GL11C.glFrontFace(GL11C.GL_CCW);
                        validateIndirectMultiDraw(
                            drawIndirectBuffer,
                            CMD_OFFSET_CUTOUT_1A_2B,
                            indirectCountBuffer,
                            CNT_OFFSET_CUTOUT_1A_2B,
                            4,
                            DRAW_INDIRECT_COMMAND_STRIDE
                        );
                        GL46C.glMultiDrawArraysIndirectCount(
                            GL11C.GL_TRIANGLES,
                            CMD_OFFSET_CUTOUT_1A_2B,
                            CNT_OFFSET_CUTOUT_1A_2B,
                            4,
                            DRAW_INDIRECT_COMMAND_STRIDE
                        );
                    }
                    if (cutoutSubVoxelCount > 0) {
                        tracker.setCullFace(false);
                        validateIndirectMultiDraw(
                            drawIndirectBuffer,
                            CMD_OFFSET_CUTOUT_1B_2B,
                            indirectCountBuffer,
                            CNT_OFFSET_CUTOUT_1B_2B,
                            4,
                            DRAW_INDIRECT_COMMAND_STRIDE
                        );
                        GL46C.glMultiDrawArraysIndirectCount(
                            GL11C.GL_TRIANGLES,
                            CMD_OFFSET_CUTOUT_1B_2B,
                            CNT_OFFSET_CUTOUT_1B_2B,
                            4,
                            DRAW_INDIRECT_COMMAND_STRIDE
                        );
                    }
                } finally {
                    profiler.endPass(p3b2Handle);
                }
            }
        } finally {
            GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, 0);
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
        }
    }

    private void executePassEndHiZ(RenderGraphExecutor.PassContext ctx) {
        if (!hiZCullingEnabled || clusterHighWaterMark <= 0 || currentFrameStaticHiZValid) {
            return;
        }
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        buildHiZPyramid(
            depthTex,
            currHiZTex,
            currHiZLevelViews,
            CMD_OFFSET_END_HIZ_SPD_DISPATCH_BASE
        );
        GL42C.glMemoryBarrier(
            GL42C.GL_TEXTURE_FETCH_BARRIER_BIT
                | GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                | GL42C.GL_FRAMEBUFFER_BARRIER_BIT
        );
    }

    private void runCompactionSequence(int passIdx) {
        String prepSubName = passIdx == 0 ? SUB_PREP_1 : SUB_PREP_2;
        String compactSubName = passIdx == 0 ? SUB_COMPACT_1 : SUB_COMPACT_2;
        String finSubName = passIdx == 0 ? SUB_FIN_1 : SUB_FIN_2;

        if (clusterHighWaterMark <= 0) {
            if (passIdx == 1) {
                int finHandle = profiler.beginPass(finSubName);
                try {
                    tracker.useProgram(finalizeIndirectProgram);
                    bindSsboRange2(drawIndirectBuffer.id(), indirectCountBuffer.id());
                    GL41C.glProgramUniform4ui(finalizeIndirectProgram, 0, passIdx, activeWidth, activeHeight, spdStepCount);
                    GL41C.glProgramUniform4ui(
                        finalizeIndirectProgram,
                        1,
                        spdStepPackedGroups[0],
                        spdStepPackedGroups[1],
                        spdStepPackedGroups[2],
                        spdStepPackedGroups[3]
                    );
                    GL41C.glProgramUniform1ui(finalizeIndirectProgram, 2, currentFrameStaticHiZValid ? 1 : 0);
                    GL43C.glDispatchCompute(1, 1, 1);
                } finally {
                    profiler.endPass(finHandle);
                }
            }
            return;
        }

        int prepHandle = profiler.beginPass(prepSubName);
        try {
            tracker.useProgram(prepareCompactProgram);
            bindSsboRange2(drawIndirectBuffer.id(), indirectCountBuffer.id());
            GL41C.glProgramUniform4ui(prepareCompactProgram, 0, passIdx, compactedPrimCapacity, activeWidth, activeHeight);
            GL41C.glProgramUniform4ui(
                prepareCompactProgram,
                1,
                hiZCullingEnabled ? 1 : 0,
                spdStepCount,
                currentFrameStaticHiZValid ? 1 : 0,
                0
            );
            GL41C.glProgramUniform4ui(
                prepareCompactProgram,
                2,
                spdStepPackedGroups[0],
                spdStepPackedGroups[1],
                spdStepPackedGroups[2],
                spdStepPackedGroups[3]
            );
            GL43C.glDispatchCompute(1, 1, 1);
            GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL42C.GL_COMMAND_BARRIER_BIT);
        } finally {
            profiler.endPass(prepHandle);
        }

        int compactHandle = profiler.beginPass(compactSubName);
        try {
            tracker.useProgram(compactPrimsProgram);
            bindSsboRange6(
                clusterMetaBuffer.id(),
                visibleClusterBuffer.id(),
                workQueueBuffer.id(),
                compactedPrimBuffer.id(),
                drawIndirectBuffer.id(),
                indirectCountBuffer.id()
            );
            GL41C.glProgramUniform1ui(compactPrimsProgram, 0, passIdx == 0 ? 0 : 24);

            validateIndirectDispatch(drawIndirectBuffer, CMD_OFFSET_COMPACT_DISPATCH);
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, drawIndirectBuffer.id());
            try {
                GL43C.glDispatchComputeIndirect(CMD_OFFSET_COMPACT_DISPATCH);
            } finally {
                GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, 0);
            }
            GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        } finally {
            profiler.endPass(compactHandle);
        }

        int finHandle = profiler.beginPass(finSubName);
        try {
            tracker.useProgram(finalizeIndirectProgram);
            tracker.bindSsboBase(0, drawIndirectBuffer.id());
            tracker.bindSsboBase(1, indirectCountBuffer.id());
            GL41C.glProgramUniform4ui(finalizeIndirectProgram, 0, passIdx, activeWidth, activeHeight, spdStepCount);
            GL41C.glProgramUniform4ui(
                finalizeIndirectProgram,
                1,
                spdStepPackedGroups[0],
                spdStepPackedGroups[1],
                spdStepPackedGroups[2],
                spdStepPackedGroups[3]
            );
            GL41C.glProgramUniform1ui(finalizeIndirectProgram, 2, currentFrameStaticHiZValid ? 1 : 0);
            GL43C.glDispatchCompute(1, 1, 1);
        } finally {
            profiler.endPass(finHandle);
        }
    }

    private void buildHiZPyramid(
        int depthTex,
        GlTexture2D hiZTex,
        int[] hiZViews,
        long spdCmdBaseOffset
    ) {
        if (spdStepCount <= 0) {
            return;
        }
        tracker.useProgram(spdHiZProgram);
        GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, drawIndirectBuffer.id());
        try {
            for (int s = 0; s < spdStepCount; s++) {
                int srcViewMip = spdStepSrcViewMips[s];
                int dstBaseMip = spdStepDstBaseMips[s];
                int numOut = spdStepNumOutMips[s];
                int srcW = spdStepSrcWidths[s];
                int srcH = spdStepSrcHeights[s];

                int srcTexId = srcViewMip < 0 ? depthTex : hiZViews[srcViewMip];
                tracker.bindTextureUnit(0, srcTexId);
                tracker.bindSampler(0, nearestMipmapNearestClampSampler.id());
                for (int m = 0; m < 6; m++) {
                    if (m < numOut) {
                        int targetMip = dstBaseMip + m;
                        tracker.bindImageTexture(
                            1 + m, hiZTex.id(), targetMip, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R32F
                        );
                    } else {
                        tracker.bindImageTexture(
                            1 + m, dummyHiZImageTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R32F
                        );
                    }
                }
                GL41C.glProgramUniform1ui(spdHiZProgram, 0, 0);
                GL41C.glProgramUniform1ui(spdHiZProgram, 1, numOut);
                GL41C.glProgramUniform2ui(spdHiZProgram, 2, srcW, srcH);

                long dispatchOffset = spdCmdBaseOffset + (long) s * 16L;
                validateIndirectDispatch(drawIndirectBuffer, dispatchOffset);
                GL43C.glDispatchComputeIndirect(dispatchOffset);
                if (s + 1 < spdStepCount) {
                    GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
                }
            }
        } finally {
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, 0);
        }
    }

    private void executePass4TileClassify(RenderGraphExecutor.PassContext ctx) {
        if (isFusedResolveActive() || !shouldUseTileBucketResolve() || activeDirectSingleBucket >= 0) {
            return;
        }
        int vbufTex = ctx.resourceHandle(RES_VBUFFER);
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);

        int tilesX = Math.max(1, (activeWidth + 7) >>> 3);
        int tilesY = Math.max(1, (activeHeight + 7) >>> 3);
        int maxTilesPerList = tilesX * tilesY;

        tracker.useProgram(tileClassifyProgram);
        texBindScratch[0] = vbufTex;
        texBindScratch[1] = depthTex;
        int nearestSamplerId = nearestClampSampler.id();
        samplerBindScratch[0] = nearestSamplerId;
        samplerBindScratch[1] = nearestSamplerId;
        tracker.bindTextureUnits(0, texBindScratch, 2);
        tracker.bindSamplers(0, samplerBindScratch, 2);
        tracker.bindImageTexture(2, hdrTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);
        bindSsboRange7(
            visibleClusterBuffer.id(),
            clusterMetaBuffer.id(),
            axisQuadBuffer.id(),
            subVoxelQuadBuffer.id(),
            materialTableBuffer.id(),
            tileListBuffer.id(),
            tileDispatchIndirectBuffer.id()
        );
        GL41C.glProgramUniform1ui(tileClassifyProgram, 0, maxTilesPerList);

        GL43C.glDispatchCompute(tilesX, tilesY, 1);
        GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL42C.GL_COMMAND_BARRIER_BIT);
    }

    private void executePass6aResolve(RenderGraphExecutor.PassContext ctx) {
        if (isFusedResolveActive()) {
            return;
        }
        float shadowParam = hybridShadowsEnabled ? 1.0f : 0.0f;
        int vbufTex = ctx.resourceHandle(RES_VBUFFER);
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);
        float biomeGridParam = biomeColorMap.isEnabled() ? (float) biomeColorMap.gridBlocksXZ() : 0.0f;

        tracker.bindTextureUnit(0, activeBlockAtlasTexId);
        tracker.bindSampler(0, 0);
        texBindScratch[0] = vbufTex;
        texBindScratch[1] = depthTex;
        int nearestSamplerId = nearestClampSampler.id();
        samplerBindScratch[0] = nearestSamplerId;
        samplerBindScratch[1] = nearestSamplerId;
        tracker.bindTextureUnits(1, texBindScratch, 2);
        tracker.bindSamplers(1, samplerBindScratch, 2);
        tracker.bindImageTexture(3, hdrTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);
        tracker.bindTextureUnit(4, biomeColorMap.textureId());
        tracker.bindSampler(4, linearRepeatSampler.id());
        tracker.bindTextureUnit(10, sectionGridTex.id());
        tracker.bindSampler(10, nearestSamplerId);
        tracker.bindTextureUnit(11, hybridShadowsEnabled ? ctx.resourceHandle(RES_SHADOW_AO) : dummyHiZImageTex.id());
        tracker.bindSampler(11, nearestSamplerId);
        if (isLumenPhotorealActive() && lumenGiDenoisedTex != null) {
            tracker.bindTextureUnit(12, lumenGiDenoisedTex.id());
            tracker.bindSampler(12, linearClampSampler.id());
            tracker.bindTextureUnit(13, skyLutTex.id());
            tracker.bindSampler(13, linearRepeatSampler.id());
            tracker.bindTextureUnit(14, atmosTransmittanceTex.id());
            tracker.bindSampler(14, linearClampSampler.id());
        }

        bindSsboRange6(
            sectionTableBuffer.id(),
            visibleClusterBuffer.id(),
            clusterMetaBuffer.id(),
            axisQuadBuffer.id(),
            subVoxelQuadBuffer.id(),
            materialTableBuffer.id()
        );

        int gridMaskX = sectionTable.maskX();
        int gridMaskY = sectionTable.maskY();
        int gridMaskZ = sectionTable.maskZ();

        if (activeDirectSingleBucket >= 0) {
            int res6aHandle = profiler.beginPass(SUB_RES_6A);
            try {
                int prog = resolveDirectSingleBucketPrograms[activeDirectSingleBucket];
                tracker.useProgram(prog);
                tracker.bindSsboBase(7, sparseLightPoolBuffer.id());
                tracker.bindTextureUnit(5, textureArrayManager.bucketTextureId(activeDirectSingleBucket));
                tracker.bindSampler(5, nearestMipmapLinearClampSampler.id());
                GL41C.glProgramUniform4f(prog, 0, 0.0f, 0.0f, biomeGridParam, shadowParam);
                GL41C.glProgramUniform4i(prog, 2, gridMaskX, gridMaskY, gridMaskZ, 1);

                int groupsX = (activeWidth + 7) >>> 3;
                int groupsY = (activeHeight + 7) >>> 3;
                GL43C.glDispatchCompute(groupsX, groupsY, 1);
            } finally {
                profiler.endPass(res6aHandle);
            }
            return;
        }

        if (shouldUseTileBucketResolve()) {
            int tilesX = Math.max(1, (activeWidth + 7) >>> 3);
            int tilesY = Math.max(1, (activeHeight + 7) >>> 3);
            int maxTilesPerList = tilesX * tilesY;

            bindSsboRangeAt2(6, tileListBuffer.id(), sparseLightPoolBuffer.id());
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, tileDispatchIndirectBuffer.id());
            try {
                // Pass 6a: single-bucket tile dispatches (7 tex/img units <= 16, zero switch)
                int res6aHandle = profiler.beginPass(SUB_RES_6A);
                try {
                    int bucketSamplerId = nearestMipmapLinearClampSampler.id();
                    for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                        if (!textureArrayManager.isBucketActive(b)) {
                            continue;
                        }
                        int prog = resolveSingleBucketPrograms[b];
                        tracker.useProgram(prog);
                        tracker.bindTextureUnit(5, textureArrayManager.bucketTextureId(b));
                        tracker.bindSampler(5, bucketSamplerId);
                        GL41C.glProgramUniform4f(prog, 0, 0.0f, 0.0f, biomeGridParam, shadowParam);
                        GL41C.glProgramUniform1ui(prog, 1, b * maxTilesPerList);
                        GL41C.glProgramUniform4i(prog, 2, gridMaskX, gridMaskY, gridMaskZ, 1);
                        long singleDispatchOffset = (long) b * 16L;
                        validateIndirectDispatch(tileDispatchIndirectBuffer, singleDispatchOffset);
                        GL43C.glDispatchComputeIndirect(singleDispatchOffset);
                    }
                } finally {
                    profiler.endPass(res6aHandle);
                }

                // Pass 6b: multi-bucket / legacy-atlas tile dispatch (11 tex/img units <= 16, C4 constant switch)
                int res6bHandle = profiler.beginPass(SUB_RES_6B);
                try {
                    tracker.useProgram(resolveTileMultiBucketProgram);
                    int bucketCount = TextureArrayBucketManager.BUCKET_COUNT;
                    int bucketSamplerId = nearestMipmapLinearClampSampler.id();
                    for (int b = 0; b < bucketCount; b++) {
                        texBindScratch[b] = textureArrayManager.bucketTextureId(b);
                        samplerBindScratch[b] = bucketSamplerId;
                    }
                    tracker.bindTextureUnits(5, texBindScratch, bucketCount);
                    tracker.bindSamplers(5, samplerBindScratch, bucketCount);
                    GL41C.glProgramUniform4f(resolveTileMultiBucketProgram, 0, 0.0f, 0.0f, biomeGridParam, shadowParam);
                    GL41C.glProgramUniform1ui(resolveTileMultiBucketProgram, 1, 5 * maxTilesPerList);
                    GL41C.glProgramUniform4i(resolveTileMultiBucketProgram, 2, gridMaskX, gridMaskY, gridMaskZ, 1);
                    validateIndirectDispatch(tileDispatchIndirectBuffer, 5L * 16L);
                    GL43C.glDispatchComputeIndirect(5L * 16L);
                } finally {
                    profiler.endPass(res6bHandle);
                }
            } finally {
                GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, 0);
            }
            return;
        }

        int res6bHandle = profiler.beginPass(SUB_RES_6B);
        try {
            tracker.useProgram(resolveMvpProgram);
            tracker.bindSsboBase(7, sparseLightPoolBuffer.id());
            int bucketCount = TextureArrayBucketManager.BUCKET_COUNT;
            int bucketSamplerId = nearestMipmapLinearClampSampler.id();
            for (int b = 0; b < bucketCount; b++) {
                texBindScratch[b] = textureArrayManager.bucketTextureId(b);
                samplerBindScratch[b] = bucketSamplerId;
            }
            tracker.bindTextureUnits(5, texBindScratch, bucketCount);
            tracker.bindSamplers(5, samplerBindScratch, bucketCount);
            GL41C.glProgramUniform4f(resolveMvpProgram, 0, 0.0f, 0.0f, biomeGridParam, shadowParam);
            GL41C.glProgramUniform4i(resolveMvpProgram, 2, gridMaskX, gridMaskY, gridMaskZ, 1);

            int groupsX = (activeWidth + 7) >>> 3;
            int groupsY = (activeHeight + 7) >>> 3;
            GL43C.glDispatchCompute(groupsX, groupsY, 1);
        } finally {
            profiler.endPass(res6bHandle);
        }
    }

    private boolean shouldUseTileBucketResolve() {
        return textureArraysEnabled && textureArrayManager.hasAllocatedLayers();
    }

    private int resolveDirectSingleBucket() {
        if (!textureArraysEnabled) {
            return -1;
        }
        int activeBucket = textureArrayManager.soleActiveBucketId();
        if (activeBucket < 0) {
            return -1;
        }
        return materialRegistry.soleArrayBucketId() == activeBucket ? activeBucket : -1;
    }

    public int activeDirectSingleBucket() {
        return activeDirectSingleBucket;
    }

    private void executePass9Composite(RenderGraphExecutor.PassContext ctx) {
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

        if (isFusedResolveActive()) {
            int vbufTex = ctx.resourceHandle(RES_VBUFFER);
            float biomeGridParam = biomeColorMap.isEnabled() ? (float) biomeColorMap.gridBlocksXZ() : 0.0f;
            int nearestSamplerId = nearestClampSampler.id();

            tracker.bindTextureUnit(0, activeBlockAtlasTexId);
            tracker.bindSampler(0, 0);
            texBindScratch[0] = vbufTex;
            texBindScratch[1] = depthTex;
            samplerBindScratch[0] = nearestSamplerId;
            samplerBindScratch[1] = nearestSamplerId;
            tracker.bindTextureUnits(1, texBindScratch, 2);
            tracker.bindSamplers(1, samplerBindScratch, 2);
            tracker.bindTextureUnit(4, biomeColorMap.textureId());
            tracker.bindSampler(4, linearRepeatSampler.id());
            tracker.bindTextureUnit(10, sectionGridTex.id());
            tracker.bindSampler(10, nearestSamplerId);
            tracker.bindTextureUnit(11, hybridShadowsEnabled ? ctx.resourceHandle(RES_SHADOW_AO) : dummyHiZImageTex.id());
            tracker.bindSampler(11, nearestSamplerId);

            bindSsboRange6(
                sectionTableBuffer.id(),
                visibleClusterBuffer.id(),
                clusterMetaBuffer.id(),
                axisQuadBuffer.id(),
                subVoxelQuadBuffer.id(),
                materialTableBuffer.id()
            );
            tracker.bindSsboBase(7, sparseLightPoolBuffer.id());

            int prog;
            int bucketSamplerId = nearestMipmapLinearClampSampler.id();
            if (activeDirectSingleBucket >= 0) {
                prog = resolveDirectFragSingleBucketPrograms[activeDirectSingleBucket];
                tracker.bindTextureUnit(5, textureArrayManager.bucketTextureId(activeDirectSingleBucket));
                tracker.bindSampler(5, bucketSamplerId);
            } else {
                prog = resolveDirectFragMultiProgram;
                int bucketCount = TextureArrayBucketManager.BUCKET_COUNT;
                for (int b = 0; b < bucketCount; b++) {
                    texBindScratch[b] = textureArrayManager.bucketTextureId(b);
                    samplerBindScratch[b] = bucketSamplerId;
                }
                tracker.bindTextureUnits(5, texBindScratch, bucketCount);
                tracker.bindSamplers(5, samplerBindScratch, bucketCount);
            }

            tracker.useProgram(prog);
            GL41C.glProgramUniform4f(prog, 0, 0.0f, 0.0f, biomeGridParam, hybridShadowsEnabled ? 1.0f : 0.0f);
            GL41C.glProgramUniform4i(prog, 2, sectionTable.maskX(), sectionTable.maskY(), sectionTable.maskZ(), 1);
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
            return;
        }

        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);
        tracker.useProgram(compositeProgram);
        texBindScratch[0] = hdrTex;
        texBindScratch[1] = depthTex;
        int nearestSamplerId = nearestClampSampler.id();
        samplerBindScratch[0] = nearestSamplerId;
        samplerBindScratch[1] = nearestSamplerId;
        tracker.bindTextureUnits(0, texBindScratch, 2);
        tracker.bindSamplers(0, samplerBindScratch, 2);

        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
    }

    private void executePass4aMotionVrs(RenderGraphExecutor.PassContext ctx) {
        if (!phase3ResourcesActive()) {
            return;
        }
        int vbufTex = ctx.resourceHandle(RES_VBUFFER);
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int motionTex = ctx.resourceHandle(RES_MOTION_VEC);
        int normalTex = ctx.resourceHandle(RES_OCT_NORMAL);
        int vrsTex = ctx.resourceHandle(RES_VRS_MASK);
        this.lastMotionVecTexId = motionTex;
        this.lastOctNormalTexId = normalTex;
        this.lastVrsMaskTexId = vrsTex;

        tracker.useProgram(motionVrsProgram);
        int nearestId = nearestClampSampler.id();
        texBindScratch[0] = vbufTex;
        texBindScratch[1] = depthTex;
        samplerBindScratch[0] = nearestId;
        samplerBindScratch[1] = nearestId;
        tracker.bindTextureUnits(0, texBindScratch, 2);
        tracker.bindSamplers(0, samplerBindScratch, 2);
        tracker.bindImageTexture(2, motionTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RG16F);
        tracker.bindImageTexture(3, normalTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RG16F);
        tracker.bindImageTexture(4, vrsTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R8UI);
        bindSsboRange2(sectionTableBuffer.id(), visibleClusterBuffer.id());
        tracker.bindSsboBase(2, clusterMetaBuffer.id());
        tracker.bindSsboBase(3, axisQuadBuffer.id());
        tracker.bindSsboBase(4, subVoxelQuadBuffer.id());

        int gx = Math.max(1, (activeWidth + 7) >>> 3);
        int gy = Math.max(1, (activeHeight + 7) >>> 3);
        GL43C.glDispatchCompute(gx, gy, 1);
    }

    private void executePass5aLightCull(RenderGraphExecutor.PassContext ctx) {
        if (!clusteredLightsEnabled || clusteredLightManager.lightCount() <= 0) {
            return;
        }
        tracker.useProgram(clusteredLightCullProgram);
        tracker.bindSsboBase(0, lightClusterBuffer.id());
        GL43C.glDispatchCompute(2, 2, 24);
    }

    private void executePass5bShadowMap(RenderGraphExecutor.PassContext ctx) {
        if (!hybridShadowsEnabled || !lastShadowMapRedrawn) {
            return;
        }
        shadowGeoDirty = false;
        tracker.bindFramebuffer(shadowMapFbo.id());
        GL11C.glViewport(0, 0, shadowMapRes, shadowMapRes);
        GL11C.glColorMask(false, false, false, false);
        tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
        tracker.setDepthTest(true);
        tracker.setDepthMask(true);
        tracker.setDepthFunc(GL11C.GL_GEQUAL);
        tracker.setCullFace(false);
        tracker.setBlend(false);
        clearFloatScratch.put(0, 0.0f).position(0).limit(1);
        GL45C.glClearNamedFramebufferfv(shadowMapFbo.id(), GL11C.GL_DEPTH, 0, clearFloatScratch);
        clearFloatScratch.limit(4);

        if (clusterHighWaterMark <= 0 || (opaqueSubVoxelCount + cutoutAxisCount + cutoutSubVoxelCount) <= 0) {
            return;
        }

        tracker.bindVertexArray(emptyVao.id());
        tracker.bindUboBase(1, shadowUboBuffer.id());
        tracker.useProgram(shadowMapProgram);
        tracker.bindTextureUnit(0, activeBlockAtlasTexId);
        tracker.bindSampler(0, 0);
        int bucketSamplerId = nearestClampSampler.id();
        for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
            texBindScratch[b] = textureArrayManager.bucketTextureId(b);
            samplerBindScratch[b] = bucketSamplerId;
        }
        tracker.bindTextureUnits(1, texBindScratch, TextureArrayBucketManager.BUCKET_COUNT);
        tracker.bindSamplers(1, samplerBindScratch, TextureArrayBucketManager.BUCKET_COUNT);
        bindSsboRange7(
            sectionTableBuffer.id(),
            visibleClusterBuffer.id(),
            compactedPrimBuffer.id(),
            axisQuadBuffer.id(),
            subVoxelQuadBuffer.id(),
            clusterMetaBuffer.id(),
            materialTableBuffer.id()
        );
        GL41C.glProgramUniform1ui(shadowMapProgram, 0, 0);

        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, drawIndirectBuffer.id());
        GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, indirectCountBuffer.id());
        try {
            if (opaqueSubVoxelCount > 0) {
                GL46C.glMultiDrawArraysIndirectCount(
                    GL11C.GL_TRIANGLES, CMD_OFFSET_OPAQUE_2A, CNT_OFFSET_OPAQUE_2A, 16, DRAW_INDIRECT_COMMAND_STRIDE
                );
            }
            if (cutoutAxisCount > 0) {
                GL46C.glMultiDrawArraysIndirectCount(
                    GL11C.GL_TRIANGLES, CMD_OFFSET_CUTOUT_1A_2A, CNT_OFFSET_CUTOUT_1A_2A, 4, DRAW_INDIRECT_COMMAND_STRIDE
                );
            }
            if (cutoutSubVoxelCount > 0) {
                GL46C.glMultiDrawArraysIndirectCount(
                    GL11C.GL_TRIANGLES, CMD_OFFSET_CUTOUT_1B_2A, CNT_OFFSET_CUTOUT_1B_2A, 4, DRAW_INDIRECT_COMMAND_STRIDE
                );
            }
        } finally {
            GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, 0);
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
        }
    }

    private void executePass5aHybridShadow(RenderGraphExecutor.PassContext ctx) {
        if (!hybridShadowsEnabled) {
            return;
        }
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int normalTex = ctx.resourceHandle(RES_OCT_NORMAL);
        int shadowAoTex = ctx.resourceHandle(RES_SHADOW_AO);
        this.lastShadowAoTexId = shadowAoTex;

        int shadowProg = isLumenPhotorealActive() ? lumenShadowAoProgram : hybridShadowProgram;
        tracker.bindUboBase(1, shadowUboBuffer.id());
        tracker.useProgram(shadowProg);
        int nearestId = nearestClampSampler.id();
        texBindScratch[0] = depthTex;
        texBindScratch[1] = normalTex;
        texBindScratch[2] = sectionGridTex.id();
        texBindScratch[3] = shadowMapTex.id();
        samplerBindScratch[0] = nearestId;
        samplerBindScratch[1] = nearestId;
        samplerBindScratch[2] = nearestId;
        samplerBindScratch[3] = nearestId;
        tracker.bindTextureUnits(0, texBindScratch, 4);
        tracker.bindSamplers(0, samplerBindScratch, 4);
        tracker.bindImageTexture(4, shadowAoTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RG16F);
        tracker.bindSsboBase(0, sectionTableBuffer.id());
        tracker.bindSsboBase(1, voxelSolidMaskBuffer.id());
        tracker.bindSsboBase(2, voxelApproxMaskBuffer.id());
        GL41C.glProgramUniform4i(
            shadowProg, 0, sectionTable.maskX(), sectionTable.maskY(), sectionTable.maskZ(), 1
        );

        int gx = Math.max(1, (activeWidth + 7) >>> 3);
        int gy = Math.max(1, (activeHeight + 7) >>> 3);
        GL43C.glDispatchCompute(gx, gy, 1);
    }

    private void executePass6cLightApply(RenderGraphExecutor.PassContext ctx) {
        if (!clusteredLightsEnabled || clusteredLightManager.lightCount() <= 0 || isFusedResolveActive()) {
            return;
        }
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int normalTex = ctx.resourceHandle(RES_OCT_NORMAL);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);

        tracker.useProgram(clusteredLightApplyProgram);
        int nearestId = nearestClampSampler.id();
        texBindScratch[0] = depthTex;
        texBindScratch[1] = normalTex;
        samplerBindScratch[0] = nearestId;
        samplerBindScratch[1] = nearestId;
        tracker.bindTextureUnits(0, texBindScratch, 2);
        tracker.bindSamplers(0, samplerBindScratch, 2);
        tracker.bindImageTexture(2, hdrTex, 0, false, 0, GL15C.GL_READ_WRITE, GL30C.GL_R11F_G11F_B10F);
        tracker.bindSsboBase(0, lightClusterBuffer.id());

        int gx = Math.max(1, (activeWidth + 7) >>> 3);
        int gy = Math.max(1, (activeHeight + 7) >>> 3);
        GL43C.glDispatchCompute(gx, gy, 1);
    }

    private void executePass8ForwardPhase4(RenderGraphExecutor.PassContext ctx) {
        if (!phase4ForwardActive()) {
            return;
        }
        int hdrFbo = ctx.resourceHandle(RES_HDR_FBO);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);
        int depthTex = ctx.resourceHandle(RES_DEPTH);

        // 1. Layer 2 static entities / kinetics (GPU frustum + meshlet sphere + normal cone cull -> draw into HDR+Depth)
        if (layer2Enabled && layer2Manager.instanceCount() > 0) {
            int p8L2Handle = profiler.beginPass(SUB_P8_L2);
            try {
                int instCount = layer2Manager.instanceCount();
                clearUIntScratch.put(0, 0).position(0).limit(1);
                GL45C.glClearNamedBufferSubData(
                    layer2VisibleCounterBuffer.id(), GL30C.GL_R32UI, 0L, 4L, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, clearUIntScratch
                );
                clearUIntScratch.limit(4);

                float offX = layer2Manager.originOffsetX();
                float offY = layer2Manager.originOffsetY();
                float offZ = layer2Manager.originOffsetZ();

                tracker.useProgram(layer2CullProgram);
                tracker.bindSsboBase(0, layer2InstanceBuffer.id());
                tracker.bindSsboBase(1, layer2MeshletBuffer.id());
                tracker.bindSsboBase(2, layer2PoseBuffer.id());
                tracker.bindSsboBase(3, layer2IndirectBuffer.id());
                tracker.bindSsboBase(4, layer2VisibleCounterBuffer.id());
                GL41C.glProgramUniform1ui(layer2CullProgram, 0, instCount);
                GL41C.glProgramUniform3f(layer2CullProgram, 1, offX, offY, offZ);
                GL43C.glDispatchCompute(Math.max(1, (instCount + 63) >>> 6), 1, 1);
                GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL42C.GL_COMMAND_BARRIER_BIT);

                // Pure GPU-driven MultiDrawArraysIndirectCount (zero CPU glGetNamedBufferSubData stall)
                tracker.bindFramebuffer(hdrFbo);
                GL11C.glViewport(0, 0, activeWidth, activeHeight);
                GL11C.glColorMask(true, true, true, true);
                tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                tracker.setDepthTest(true);
                tracker.setDepthMask(true);
                tracker.setDepthFunc(GL11C.GL_GEQUAL);
                tracker.setCullFace(true);
                GL11C.glCullFace(GL11C.GL_BACK);
                GL11C.glFrontFace(GL11C.GL_CCW);
                tracker.setBlend(false);
                tracker.bindVertexArray(emptyVao.id());
                tracker.useProgram(layer2EntityProgram);
                GL41C.glProgramUniform3f(layer2EntityProgram, 1, offX, offY, offZ);
                tracker.bindTextureUnit(0, activeBlockAtlasTexId);
                tracker.bindSampler(0, 0);
                tracker.bindSsboBase(0, layer2VertexBuffer.id());
                tracker.bindSsboBase(1, layer2InstanceBuffer.id());
                tracker.bindSsboBase(2, layer2PoseBuffer.id());
                tracker.bindSsboBase(3, layer2KineticBuffer.id());
                tracker.bindSsboBase(4, materialTableBuffer.id());
                GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, layer2IndirectBuffer.id());
                GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, layer2VisibleCounterBuffer.id());
                try {
                    GL46C.glMultiDrawArraysIndirectCount(GL11C.GL_TRIANGLES, 0L, 0L, instCount, 16);
                } finally {
                    GL15C.glBindBuffer(GL46C.GL_PARAMETER_BUFFER, 0);
                    GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
                }
                GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);
            } finally {
                profiler.endPass(p8L2Handle);
            }
        }

        // 2. Layer 3 Dynamic per-frame geometry
        if (layer2Enabled && layer3DynamicRing.vertexCount() > 0) {
            tracker.bindFramebuffer(hdrFbo);
            GL11C.glViewport(0, 0, activeWidth, activeHeight);
            GL11C.glColorMask(true, true, true, true);
            tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
            tracker.setDepthTest(true);
            tracker.setDepthMask(true);
            tracker.setDepthFunc(GL11C.GL_GEQUAL);
            tracker.setCullFace(false);
            tracker.setBlend(true);
            GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
            tracker.bindVertexArray(emptyVao.id());
            tracker.useProgram(layer3DynamicProgram);
            tracker.bindTextureUnit(0, activeBlockAtlasTexId);
            tracker.bindSampler(0, 0);
            tracker.bindSsboBase(0, layer3VertexBuffer.id());
            tracker.bindSsboBase(1, materialTableBuffer.id());
            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, layer3DynamicRing.vertexCount());
            tracker.setBlend(false);
        }

        // 3. Layer 1c Translucent Pass 8 (Water SSR -> Weighted-Blended OIT -> Additive/Special)
        if (translucentPassEnabled && translucentManager.countQuads() > 0) {
            int waterOff = translucentBucketOffsets[TranslucentPassManager.BUCKET_WATER_SSR];
            int waterCount = translucentBucketCounts[TranslucentPassManager.BUCKET_WATER_SSR];
            if (waterCount > 0) {
                int snapshotTex = ctx.resourceHandle(RES_HDR_SNAPSHOT);
                GL43C.glCopyImageSubData(
                    hdrTex, GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
                    snapshotTex, GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
                    activeWidth, activeHeight, 1
                );
                GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

                tracker.bindFramebuffer(hdrFbo);
                GL11C.glViewport(0, 0, activeWidth, activeHeight);
                GL11C.glColorMask(true, true, true, true);
                tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                tracker.setDepthTest(true);
                tracker.setDepthMask(false);
                tracker.setDepthFunc(GL11C.GL_GEQUAL);
                tracker.setCullFace(false);
                tracker.setBlend(true);
                GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);

                tracker.bindVertexArray(emptyVao.id());
                tracker.useProgram(waterSsrProgram);
                tracker.bindTextureUnit(0, activeBlockAtlasTexId);
                tracker.bindSampler(0, 0);
                tracker.bindTextureUnit(1, snapshotTex);
                tracker.bindSampler(1, nearestClampSampler.id());
                tracker.bindTextureUnit(2, depthTex);
                tracker.bindSampler(2, nearestClampSampler.id());
                tracker.bindTextureUnit(3, skyLutTex.id());
                tracker.bindSampler(3, linearRepeatSampler.id());
                tracker.bindSsboBase(0, sectionTableBuffer.id());
                tracker.bindSsboBase(1, translucentQuadBuffer.id());
                tracker.bindSsboBase(2, materialTableBuffer.id());
                GL41C.glProgramUniform1ui(waterSsrProgram, 0, waterOff);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, waterCount * 6);
                tracker.setBlend(false);
                tracker.setDepthMask(true);
            }

            int oitOff = translucentBucketOffsets[TranslucentPassManager.BUCKET_OIT_TRANSLUCENT];
            int oitCount = translucentBucketCounts[TranslucentPassManager.BUCKET_OIT_TRANSLUCENT];
            if (oitCount > 0) {
                int oitFbo = ctx.resourceHandle(RES_OIT_FBO);
                int accumTex = ctx.resourceHandle(RES_OIT_ACCUM);
                int revealTex = ctx.resourceHandle(RES_OIT_REVEAL);
                clearFloatScratch.clear();
                clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
                GL45C.glClearNamedFramebufferfv(oitFbo, GL11C.GL_COLOR, 0, clearFloatScratch);
                clearFloatScratch.put(0, 1.0f).position(0).limit(1);
                GL45C.glClearNamedFramebufferfv(oitFbo, GL11C.GL_COLOR, 1, clearFloatScratch);
                clearFloatScratch.clear();

                tracker.bindFramebuffer(oitFbo);
                GL11C.glViewport(0, 0, activeWidth, activeHeight);
                GL11C.glColorMask(true, true, true, true);
                tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                tracker.setDepthTest(true);
                tracker.setDepthMask(false);
                tracker.setDepthFunc(GL11C.GL_GEQUAL);
                tracker.setCullFace(false);
                tracker.setBlend(true);
                GL40C.glBlendFunci(0, GL11C.GL_ONE, GL11C.GL_ONE);
                GL40C.glBlendFunci(1, GL11C.GL_ZERO, GL11C.GL_ONE_MINUS_SRC_COLOR);

                tracker.bindVertexArray(emptyVao.id());
                tracker.useProgram(oitTranslucentProgram);
                tracker.bindTextureUnit(0, activeBlockAtlasTexId);
                tracker.bindSampler(0, 0);
                tracker.bindSsboBase(0, sectionTableBuffer.id());
                tracker.bindSsboBase(1, translucentQuadBuffer.id());
                tracker.bindSsboBase(2, materialTableBuffer.id());
                GL41C.glProgramUniform1ui(oitTranslucentProgram, 0, oitOff);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, oitCount * 6);

                GL42C.glMemoryBarrier(GL42C.GL_FRAMEBUFFER_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
                tracker.bindFramebuffer(hdrFbo);
                tracker.setDepthTest(false);
                GL11C.glBlendFunc(GL11C.GL_ONE, GL11C.GL_ONE_MINUS_SRC_ALPHA);
                tracker.useProgram(oitResolveProgram);
                tracker.bindTextureUnit(0, accumTex);
                tracker.bindSampler(0, nearestClampSampler.id());
                tracker.bindTextureUnit(1, revealTex);
                tracker.bindSampler(1, nearestClampSampler.id());
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
                tracker.setBlend(false);
                tracker.setDepthMask(true);
            }

            int addOff = translucentBucketOffsets[TranslucentPassManager.BUCKET_ADDITIVE_SPECIAL];
            int addCount = translucentBucketCounts[TranslucentPassManager.BUCKET_ADDITIVE_SPECIAL];
            if (addCount > 0) {
                tracker.bindFramebuffer(hdrFbo);
                GL11C.glViewport(0, 0, activeWidth, activeHeight);
                GL11C.glColorMask(true, true, true, true);
                tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                tracker.setDepthTest(true);
                tracker.setDepthMask(false);
                tracker.setDepthFunc(GL11C.GL_GEQUAL);
                tracker.setCullFace(false);
                tracker.setBlend(true);
                GL11C.glBlendFunc(GL11C.GL_ONE, GL11C.GL_ONE);

                tracker.bindVertexArray(emptyVao.id());
                tracker.useProgram(additiveSpecialProgram);
                tracker.bindTextureUnit(0, activeBlockAtlasTexId);
                tracker.bindSampler(0, 0);
                tracker.bindSsboBase(0, sectionTableBuffer.id());
                tracker.bindSsboBase(1, translucentQuadBuffer.id());
                tracker.bindSsboBase(2, materialTableBuffer.id());
                GL41C.glProgramUniform1ui(additiveSpecialProgram, 0, addOff);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, addCount * 6);
                tracker.setBlend(false);
                tracker.setDepthMask(true);
            }
        }

        // 4. GPU Particle compute simulate + SolidMask collision + billboard draw
        if (gpuParticlesEnabled) {
            clearUIntScratch.put(0, 0).position(0).limit(1);
            GL45C.glClearNamedBufferSubData(
                particleIndirectBuffer.id(), GL30C.GL_R32UI, 4L, 4L, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, clearUIntScratch
            );
            clearUIntScratch.limit(4);

            tracker.useProgram(particleUpdateProgram);
            tracker.bindTextureUnit(0, sectionGridTex.id());
            tracker.bindSampler(0, nearestClampSampler.id());
            tracker.bindSsboBase(0, particleBuffer.id());
            tracker.bindSsboBase(1, sectionTableBuffer.id());
            tracker.bindSsboBase(2, voxelSolidMaskBuffer.id());
            tracker.bindSsboBase(3, particleIndirectBuffer.id());
            tracker.bindSsboBase(4, particleAliveBuffer.id());
            GL41C.glProgramUniform1f(particleUpdateProgram, 0, 1.0f / 60.0f);
            GL41C.glProgramUniform1ui(particleUpdateProgram, 1, gpuParticles.maxParticles());
            GL41C.glProgramUniform4i(
                particleUpdateProgram, 2, sectionTable.maskX(), sectionTable.maskY(), sectionTable.maskZ(), 1
            );
            GL43C.glDispatchCompute(Math.max(1, (gpuParticles.maxParticles() + 63) >>> 6), 1, 1);
            GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL42C.GL_COMMAND_BARRIER_BIT);

            GL45C.glGetNamedBufferSubData(particleIndirectBuffer.id(), 0L, particleReadbackScratch);
            int alive = particleReadbackScratch.get(1);
            if (alive > 0) {
                tracker.bindFramebuffer(hdrFbo);
                GL11C.glViewport(0, 0, activeWidth, activeHeight);
                GL11C.glColorMask(true, true, true, true);
                tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                tracker.setDepthTest(true);
                tracker.setDepthMask(false);
                tracker.setDepthFunc(GL11C.GL_GEQUAL);
                tracker.setCullFace(false);
                tracker.setBlend(true);
                GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
                tracker.bindVertexArray(emptyVao.id());
                tracker.useProgram(particleRenderProgram);
                tracker.bindSsboBase(0, particleBuffer.id());
                tracker.bindSsboBase(1, particleAliveBuffer.id());
                GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, particleIndirectBuffer.id());
                try {
                    GL40C.glDrawArraysIndirect(GL11C.GL_TRIANGLES, 0L);
                } finally {
                    GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, 0);
                }
                tracker.setBlend(false);
                tracker.setDepthMask(true);
            }
        }
        GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
    }

    /**
     * Renders queued MSDF glyphs from {@link #msdfTextRenderer} onto the currently bound FBO.
     */
    public void renderMsdfBatchToCurrentFbo(int msdfAtlasTexId, int width, int height) {
        ensureOpen();
        if (!msdfTextEnabled || msdfTextRenderer.glyphCount() <= 0) {
            return;
        }
        tracker.bindUboBase(0, frameUboBuffer.id());
        GL11C.glViewport(0, 0, width, height);
        tracker.setDepthTest(false);
        tracker.setBlend(true);
        GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(msdfTextProgram);
        tracker.bindTextureUnit(0, msdfAtlasTexId);
        tracker.bindSampler(0, linearRepeatSampler.id());
        tracker.bindSsboBase(0, msdfGlyphBuffer.id());
        GL31C.glDrawArraysInstanced(GL11C.GL_TRIANGLES, 0, 6, msdfTextRenderer.glyphCount());
        tracker.setBlend(false);
    }

    /**
     * Blits cached Dirty-GUI texture onto the currently bound framebuffer.
     */
    public void blitCachedGuiTexture(int cachedGuiTexId, int width, int height) {
        ensureOpen();
        GL11C.glViewport(0, 0, width, height);
        tracker.setDepthTest(false);
        tracker.setBlend(true);
        GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
        tracker.bindVertexArray(emptyVao.id());
        tracker.useProgram(guiBlitProgram);
        tracker.bindTextureUnit(0, cachedGuiTexId);
        tracker.bindSampler(0, nearestClampSampler.id());
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        tracker.setBlend(false);
    }

    private void ensurePhase5Textures(int width, int height) {
        if (phase5TexWidth == width && phase5TexHeight == height && postScratchTex != null) {
            return;
        }
        closePhase5ResolutionTextures();
        this.cloudHistoryPrevTex = createRgba16fTex(width, height, "cloudHistoryPrevTex");
        this.cloudHistoryCurrTex = createRgba16fTex(width, height, "cloudHistoryCurrTex");
        this.taauHistoryPrevTex = createRgba16fTex(width, height, "taauHistoryPrevTex");
        this.taauHistoryCurrTex = createRgba16fTex(width, height, "taauHistoryCurrTex");
        this.postScratchTex = new GlTexture2D();
        this.postScratchTex.allocateImmutable(1, GL30C.GL_R11F_G11F_B10F, width, height);
        this.postScratchTex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
        this.postScratchTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        this.postScratchTex.setLabel("postScratchTex");
        this.phase5TexWidth = width;
        this.phase5TexHeight = height;
    }

    private GlTexture2D createRgba16fTex(int width, int height, String label) {
        GlTexture2D tex = new GlTexture2D();
        tex.allocateImmutable(1, GL30C.GL_RGBA16F, width, height);
        tex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
        tex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        tex.setLabel(label);
        clearFloatScratch.clear();
        clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
        GL45C.glClearTexImage(tex.id(), 0, GL11C.GL_RGBA, GL11C.GL_FLOAT, clearFloatScratch);
        return tex;
    }

    private void closePhase5ResolutionTextures() {
        if (cloudHistoryPrevTex != null) { cloudHistoryPrevTex.close(); cloudHistoryPrevTex = null; }
        if (cloudHistoryCurrTex != null) { cloudHistoryCurrTex.close(); cloudHistoryCurrTex = null; }
        if (taauHistoryPrevTex != null) { taauHistoryPrevTex.close(); taauHistoryPrevTex = null; }
        if (taauHistoryCurrTex != null) { taauHistoryCurrTex.close(); taauHistoryCurrTex = null; }
        if (postScratchTex != null) { postScratchTex.close(); postScratchTex = null; }
        cloudHistoryValid = false;
        phase5TexWidth = -1;
        phase5TexHeight = -1;
    }

    private void ensureLumenTextures(int width, int height) {
        if (lumenTexWidth == width && lumenTexHeight == height && lumenPrevHdrTex != null) {
            return;
        }
        closeLumenTextures();
        this.lumenPrevHdrTex = new GlTexture2D();
        this.lumenPrevHdrTex.allocateImmutable(1, GL30C.GL_R11F_G11F_B10F, width, height);
        this.lumenPrevHdrTex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
        this.lumenPrevHdrTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        this.lumenPrevHdrTex.setLabel("lumenPrevHdrTex");
        clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
        GL45C.glClearTexImage(this.lumenPrevHdrTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_FLOAT, clearFloatScratch);

        int halfW = Math.max(1, (width + 1) >>> 1);
        int halfH = Math.max(1, (height + 1) >>> 1);
        this.lumenGiHistoryPrevTex = createRgba16fTex(halfW, halfH, "lumenGiHistoryPrevTex");
        this.lumenGiHistoryCurrTex = createRgba16fTex(halfW, halfH, "lumenGiHistoryCurrTex");
        this.lumenGiScratchTex = createRgba16fTex(halfW, halfH, "lumenGiScratchTex");
        this.lumenGiDenoisedTex = createRgba16fTex(halfW, halfH, "lumenGiDenoisedTex");

        this.lumenFroxelPrevTex = createRgba16fTex3D(FROXEL_WIDTH, FROXEL_HEIGHT, FROXEL_DEPTH, "lumenFroxelPrevTex");
        this.lumenFroxelCurrTex = createRgba16fTex3D(FROXEL_WIDTH, FROXEL_HEIGHT, FROXEL_DEPTH, "lumenFroxelCurrTex");
        this.lumenFroxelIntegratedTex = createRgba16fTex3D(FROXEL_WIDTH, FROXEL_HEIGHT, FROXEL_DEPTH, "lumenFroxelIntegratedTex");

        int mw = halfW;
        int mh = halfH;
        for (int i = 0; i < BLOOM_MIP_COUNT; i++) {
            GlTexture2D mip = new GlTexture2D();
            mip.allocateImmutable(1, GL30C.GL_R11F_G11F_B10F, mw, mh);
            mip.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
            mip.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
            mip.setLabel("lumenBloomDown_" + i);
            this.lumenBloomDownMips[i] = mip;
            if (i < BLOOM_MIP_COUNT - 1) {
                GlTexture2D up = new GlTexture2D();
                up.allocateImmutable(1, GL30C.GL_R11F_G11F_B10F, mw, mh);
                up.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
                up.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                up.setLabel("lumenBloomUp_" + i);
                this.lumenBloomUpScratch[i] = up;
            }
            mw = Math.max(1, mw >>> 1);
            mh = Math.max(1, mh >>> 1);
        }

        this.lumenTexWidth = width;
        this.lumenTexHeight = height;
        this.lumenHistoryValid = false;
    }

    private GlTexture3D createRgba16fTex3D(int width, int height, int depth, String label) {
        GlTexture3D tex = new GlTexture3D();
        tex.allocateImmutable(1, GL30C.GL_RGBA16F, width, height, depth);
        tex.setFilter(GL11C.GL_LINEAR, GL11C.GL_LINEAR);
        tex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        tex.setLabel(label);
        clearFloatScratch.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
        GL45C.glClearTexImage(tex.id(), 0, GL11C.GL_RGBA, GL11C.GL_FLOAT, clearFloatScratch);
        return tex;
    }

    private void closeLumenTextures() {
        if (lumenPrevHdrTex != null) { lumenPrevHdrTex.close(); lumenPrevHdrTex = null; }
        if (lumenGiHistoryPrevTex != null) { lumenGiHistoryPrevTex.close(); lumenGiHistoryPrevTex = null; }
        if (lumenGiHistoryCurrTex != null) { lumenGiHistoryCurrTex.close(); lumenGiHistoryCurrTex = null; }
        if (lumenGiScratchTex != null) { lumenGiScratchTex.close(); lumenGiScratchTex = null; }
        if (lumenGiDenoisedTex != null) { lumenGiDenoisedTex.close(); lumenGiDenoisedTex = null; }
        if (lumenFroxelPrevTex != null) { lumenFroxelPrevTex.close(); lumenFroxelPrevTex = null; }
        if (lumenFroxelCurrTex != null) { lumenFroxelCurrTex.close(); lumenFroxelCurrTex = null; }
        if (lumenFroxelIntegratedTex != null) { lumenFroxelIntegratedTex.close(); lumenFroxelIntegratedTex = null; }
        for (int i = 0; i < BLOOM_MIP_COUNT; i++) {
            if (lumenBloomDownMips[i] != null) { lumenBloomDownMips[i].close(); lumenBloomDownMips[i] = null; }
            if (i < BLOOM_MIP_COUNT - 1 && lumenBloomUpScratch[i] != null) {
                lumenBloomUpScratch[i].close();
                lumenBloomUpScratch[i] = null;
            }
        }
        lumenHistoryValid = false;
        lumenTexWidth = -1;
        lumenTexHeight = -1;
    }

    private void executePass5cLumenGi(RenderGraphExecutor.PassContext ctx) {
        if (!isLumenPhotorealActive()) {
            return;
        }
        ensurePhase5Textures(activeWidth, activeHeight);
        ensureLumenTextures(activeWidth, activeHeight);
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int normalTex = ctx.resourceHandle(RES_OCT_NORMAL);
        int motionTex = ctx.resourceHandle(RES_MOTION_VEC);
        int nearestId = nearestClampSampler.id();
        int linClampId = linearClampSampler.id();

        // 1. Pre-compute live Sky LUT first so Half-Res GI pulls sky portal radiance immediately
        tracker.useProgram(skyLutProgram);
        texBindScratch[0] = atmosTransmittanceTex.id();
        texBindScratch[1] = atmosMultiScatterTex.id();
        samplerBindScratch[0] = linClampId;
        samplerBindScratch[1] = linClampId;
        tracker.bindTextureUnits(1, texBindScratch, 2);
        tracker.bindSamplers(1, samplerBindScratch, 2);
        tracker.bindImageTexture(0, skyLutTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
        GL43C.glDispatchCompute(256 >>> 3, 128 >>> 3, 1);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

        // 2. Half-Res Screen-Space + 4x4x4 Brick-Skip Voxel GI
        int halfW = Math.max(1, (activeWidth + 1) >>> 1);
        int halfH = Math.max(1, (activeHeight + 1) >>> 1);
        int halfGx = Math.max(1, (halfW + 7) >>> 3);
        int halfGy = Math.max(1, (halfH + 7) >>> 3);

        tracker.useProgram(lumenVoxelGiProgram);
        texBindScratch[0] = depthTex;
        texBindScratch[1] = normalTex;
        texBindScratch[2] = lumenPrevHdrTex.id();
        texBindScratch[3] = sectionGridTex.id();
        texBindScratch[4] = skyLutTex.id();
        texBindScratch[5] = lumenGiHistoryPrevTex.id();
        texBindScratch[6] = motionTex;
        samplerBindScratch[0] = nearestId;
        samplerBindScratch[1] = nearestId;
        samplerBindScratch[2] = linClampId;
        samplerBindScratch[3] = nearestId;
        samplerBindScratch[4] = linearRepeatSampler.id();
        samplerBindScratch[5] = linClampId;
        samplerBindScratch[6] = nearestId;
        tracker.bindTextureUnits(0, texBindScratch, 7);
        tracker.bindSamplers(0, samplerBindScratch, 7);
        tracker.bindImageTexture(7, lumenGiHistoryCurrTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
        tracker.bindSsboBase(0, sectionTableBuffer.id());
        tracker.bindSsboBase(1, voxelSolidMaskBuffer.id());
        tracker.bindSsboBase(2, voxelApproxMaskBuffer.id());
        tracker.bindSsboBase(3, sparseLightPoolBuffer.id());
        GL41C.glProgramUniform4i(lumenVoxelGiProgram, 0, sectionTable.maskX(), sectionTable.maskY(), sectionTable.maskZ(), 1);
        GL41C.glProgramUniform1ui(lumenVoxelGiProgram, 1, lumenHistoryValid ? 0 : 1);
        GL43C.glDispatchCompute(halfGx, halfGy, 1);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

        // 3. 2-pass Edge-Stopping A-Trous Spatial Denoiser
        tracker.useProgram(lumenGiDenoiseProgram);
        texBindScratch[0] = lumenGiHistoryCurrTex.id();
        texBindScratch[1] = depthTex;
        texBindScratch[2] = normalTex;
        samplerBindScratch[0] = linClampId;
        samplerBindScratch[1] = nearestId;
        samplerBindScratch[2] = nearestId;
        tracker.bindTextureUnits(0, texBindScratch, 3);
        tracker.bindSamplers(0, samplerBindScratch, 3);
        tracker.bindImageTexture(3, lumenGiScratchTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
        GL41C.glProgramUniform1i(lumenGiDenoiseProgram, 0, 1);
        GL43C.glDispatchCompute(halfGx, halfGy, 1);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

        tracker.bindTextureUnit(0, lumenGiScratchTex.id());
        tracker.bindSampler(0, linClampId);
        tracker.bindImageTexture(3, lumenGiDenoisedTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
        GL41C.glProgramUniform1i(lumenGiDenoiseProgram, 0, 2);
        GL43C.glDispatchCompute(halfGx, halfGy, 1);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    private void executePass7Phase5AtmosAndClipmap(RenderGraphExecutor.PassContext ctx) {
        if (!phase5PostActive()) {
            return;
        }
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);

        if (isCustomSkyActive()) {
            ensurePhase5Textures(activeWidth, activeHeight);
            int motionTex = ctx.resourceHandle(RES_MOTION_VEC);
            boolean lumenActive = isLumenPhotorealActive();

            if (!lumenActive) {
                tracker.useProgram(skyLutProgram);
                tracker.bindImageTexture(0, skyLutTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
                GL43C.glDispatchCompute(256 >>> 3, 128 >>> 3, 1);
                GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
            }

            tracker.useProgram(volumetricCloudsProgram);
            int linearId = linearRepeatSampler.id();
            int nearestId = nearestClampSampler.id();
            texBindScratch[0] = depthTex;
            texBindScratch[1] = skyLutTex.id();
            texBindScratch[2] = motionTex;
            texBindScratch[3] = cloudHistoryPrevTex.id();
            samplerBindScratch[0] = nearestId;
            samplerBindScratch[1] = linearId;
            samplerBindScratch[2] = nearestId;
            samplerBindScratch[3] = linearId;
            tracker.bindTextureUnits(0, texBindScratch, 4);
            tracker.bindSamplers(0, samplerBindScratch, 4);
            if (lumenActive) {
                tracker.bindTextureUnit(6, atmosTransmittanceTex.id());
                tracker.bindSampler(6, linearClampSampler.id());
            }
            tracker.bindImageTexture(4, cloudHistoryCurrTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
            tracker.bindImageTexture(5, hdrTex, 0, false, 0, GL15C.GL_READ_WRITE, GL30C.GL_R11F_G11F_B10F);
            GL41C.glProgramUniform1ui(volumetricCloudsProgram, 0, cloudHistoryValid ? 0 : 1);
            GL43C.glDispatchCompute(Math.max(1, (activeWidth + 7) >>> 3), Math.max(1, (activeHeight + 7) >>> 3), 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
            cloudHistoryValid = true;
        }

        if (voxelClipmapsEnabled && voxelClipmapCache.isEffectivelyEnabled() && voxelClipmapCache.activeColumnCount() > 0) {
            tracker.useProgram(voxelClipmapRaymarchProgram);
            tracker.bindTextureUnit(0, depthTex);
            tracker.bindSampler(0, nearestClampSampler.id());
            tracker.bindImageTexture(1, hdrTex, 0, false, 0, GL15C.GL_READ_WRITE, GL30C.GL_R11F_G11F_B10F);
            tracker.bindSsboBase(0, clipmapColumnBuffer.id());
            GL41C.glProgramUniform1ui(voxelClipmapRaymarchProgram, 0, voxelClipmapCache.activeColumnCount());
            GL41C.glProgramUniform1f(voxelClipmapRaymarchProgram, 1, (float) voxelClipmapCache.renderDistanceBlocks());
            GL43C.glDispatchCompute(Math.max(1, (activeWidth + 7) >>> 3), Math.max(1, (activeHeight + 7) >>> 3), 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
        }
    }

    private void executePass8bLumenFroxel(RenderGraphExecutor.PassContext ctx) {
        if (!isLumenPhotorealActive()) {
            return;
        }
        ensureLumenTextures(activeWidth, activeHeight);
        int depthTex = ctx.resourceHandle(RES_DEPTH);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);

        // Preserve clean fog-free HDR scene for next frame's Lumen multi-bounce GI
        GL43C.glCopyImageSubData(
            hdrTex, GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
            lumenPrevHdrTex.id(), GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
            activeWidth, activeHeight, 1
        );
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

        int linClampId = linearClampSampler.id();
        int nearestId = nearestClampSampler.id();
        int fxGx = (FROXEL_WIDTH + 7) >>> 3;
        int fxGy = (FROXEL_HEIGHT + 7) >>> 3;
        int fxGz = (FROXEL_DEPTH + 3) >>> 2;

        tracker.useProgram(lumenFroxelInjectProgram);
        texBindScratch[0] = sectionGridTex.id();
        texBindScratch[1] = atmosTransmittanceTex.id();
        texBindScratch[2] = skyLutTex.id();
        texBindScratch[3] = lumenFroxelPrevTex.id();
        samplerBindScratch[0] = nearestId;
        samplerBindScratch[1] = linClampId;
        samplerBindScratch[2] = linearRepeatSampler.id();
        samplerBindScratch[3] = linClampId;
        tracker.bindTextureUnits(0, texBindScratch, 4);
        tracker.bindSamplers(0, samplerBindScratch, 4);
        tracker.bindImageTexture(4, lumenFroxelCurrTex.id(), 0, true, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
        tracker.bindSsboBase(0, sectionTableBuffer.id());
        tracker.bindSsboBase(1, voxelSolidMaskBuffer.id());
        tracker.bindSsboBase(2, sparseLightPoolBuffer.id());
        GL41C.glProgramUniform4i(lumenFroxelInjectProgram, 0, sectionTable.maskX(), sectionTable.maskY(), sectionTable.maskZ(), 1);
        GL41C.glProgramUniform1ui(lumenFroxelInjectProgram, 1, lumenHistoryValid ? 0 : 1);
        GL43C.glDispatchCompute(fxGx, fxGy, fxGz);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

        tracker.useProgram(lumenFroxelScatterProgram);
        tracker.bindTextureUnit(0, lumenFroxelCurrTex.id());
        tracker.bindSampler(0, nearestId);
        tracker.bindImageTexture(1, lumenFroxelIntegratedTex.id(), 0, true, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
        GL43C.glDispatchCompute(fxGx, fxGy, 1);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

        tracker.useProgram(lumenFroxelApplyProgram);
        texBindScratch[0] = depthTex;
        texBindScratch[1] = lumenFroxelIntegratedTex.id();
        texBindScratch[2] = atmosTransmittanceTex.id();
        samplerBindScratch[0] = nearestId;
        samplerBindScratch[1] = linClampId;
        samplerBindScratch[2] = linClampId;
        tracker.bindTextureUnits(0, texBindScratch, 3);
        tracker.bindSamplers(0, samplerBindScratch, 3);
        tracker.bindImageTexture(3, hdrTex, 0, false, 0, GL15C.GL_READ_WRITE, GL30C.GL_R11F_G11F_B10F);
        GL43C.glDispatchCompute(Math.max(1, (activeWidth + 7) >>> 3), Math.max(1, (activeHeight + 7) >>> 3), 1);
        GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
        this.lumenHistoryValid = true;
    }

    private void executePass9aPhase5TaauAndBloom(RenderGraphExecutor.PassContext ctx) {
        boolean lumenActive = isLumenPhotorealActive();
        if (!taauDrsEnabled && !lumenActive) {
            return;
        }
        ensurePhase5Textures(activeWidth, activeHeight);
        int hdrTex = ctx.resourceHandle(RES_HDR_COLOR);
        int motionTex = ctx.resourceHandle(RES_MOTION_VEC);
        int nearestId = nearestClampSampler.id();
        int linearId = linearRepeatSampler.id();
        int linClampId = linearClampSampler.id();

        int resolvedSrcTex = hdrTex;
        if (taauDrsEnabled) {
            tracker.useProgram(taauResolveProgram);
            texBindScratch[0] = hdrTex;
            texBindScratch[1] = taauHistoryPrevTex.id();
            texBindScratch[2] = motionTex;
            samplerBindScratch[0] = linClampId;
            samplerBindScratch[1] = linClampId;
            samplerBindScratch[2] = nearestId;
            tracker.bindTextureUnits(0, texBindScratch, 3);
            tracker.bindSamplers(0, samplerBindScratch, 3);
            tracker.bindImageTexture(3, taauHistoryCurrTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA16F);
            GL43C.glDispatchCompute(Math.max(1, (activeWidth + 7) >>> 3), Math.max(1, (activeHeight + 7) >>> 3), 1);
            GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
            resolvedSrcTex = taauHistoryCurrTex.id();
        }

        if (lumenActive) {
            ensureLumenTextures(activeWidth, activeHeight);

            long nowNs = System.nanoTime();
            float dtSec = (float) Math.max(0.004, Math.min(0.10, (nowNs - lastLumenExposeNs) * 1.0e-9));
            lastLumenExposeNs = nowNs;

            int halfW = Math.max(1, (activeWidth + 1) >>> 1);
            int halfH = Math.max(1, (activeHeight + 1) >>> 1);
            tracker.useProgram(lumenExposureHistProgram);
            tracker.bindTextureUnit(0, resolvedSrcTex);
            tracker.bindSampler(0, nearestId);
            tracker.bindSsboBase(0, lumenExposureBuffer.id());
            GL43C.glDispatchCompute(Math.max(1, (halfW + 15) >>> 4), Math.max(1, (halfH + 15) >>> 4), 1);
            GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

            tracker.useProgram(lumenExposureAdaptProgram);
            tracker.bindSsboBase(0, lumenExposureBuffer.id());
            GL41C.glProgramUniform4f(lumenExposureAdaptProgram, 0, dtSec, 0.26f, 0.60f, 2.40f);
            GL43C.glDispatchCompute(1, 1, 1);
            GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

            // 5-Mip Dual-Kawase Bloom Downsample
            tracker.useProgram(lumenBloomDownProgram);
            int prevMipTex = resolvedSrcTex;
            for (int i = 0; i < BLOOM_MIP_COUNT; i++) {
                GlTexture2D dst = lumenBloomDownMips[i];
                tracker.bindTextureUnit(0, prevMipTex);
                tracker.bindSampler(0, linClampId);
                tracker.bindImageTexture(1, dst.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);
                GL41C.glProgramUniform1ui(lumenBloomDownProgram, 0, i == 0 ? 1 : 0);
                GL43C.glDispatchCompute(Math.max(1, (dst.width() + 7) >>> 3), Math.max(1, (dst.height() + 7) >>> 3), 1);
                GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
                prevMipTex = dst.id();
            }

            // Dual-Kawase Bloom Upsample + Auto-Exposure Final Combine
            tracker.useProgram(lumenBloomUpProgram);
            tracker.bindSsboBase(0, lumenExposureBuffer.id());
            int lowTexId = lumenBloomDownMips[BLOOM_MIP_COUNT - 1].id();
            for (int i = BLOOM_MIP_COUNT - 2; i >= 0; i--) {
                GlTexture2D baseMip = lumenBloomDownMips[i];
                GlTexture2D dstUp = lumenBloomUpScratch[i];
                texBindScratch[0] = lowTexId;
                texBindScratch[1] = baseMip.id();
                samplerBindScratch[0] = linClampId;
                samplerBindScratch[1] = linClampId;
                tracker.bindTextureUnits(0, texBindScratch, 2);
                tracker.bindSamplers(0, samplerBindScratch, 2);
                tracker.bindImageTexture(2, dstUp.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);
                GL41C.glProgramUniform4f(lumenBloomUpProgram, 0, 1.0f, 0.72f, 0.0f, 1.0f);
                GL43C.glDispatchCompute(Math.max(1, (dstUp.width() + 7) >>> 3), Math.max(1, (dstUp.height() + 7) >>> 3), 1);
                GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
                lowTexId = dstUp.id();
            }

            texBindScratch[0] = lowTexId;
            texBindScratch[1] = resolvedSrcTex;
            samplerBindScratch[0] = linClampId;
            samplerBindScratch[1] = linClampId;
            tracker.bindTextureUnits(0, texBindScratch, 2);
            tracker.bindSamplers(0, samplerBindScratch, 2);
            tracker.bindImageTexture(2, postScratchTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);
            GL41C.glProgramUniform4f(lumenBloomUpProgram, 0, 1.15f, 0.068f, 1.0f, 1.05f);
            GL43C.glDispatchCompute(Math.max(1, (activeWidth + 7) >>> 3), Math.max(1, (activeHeight + 7) >>> 3), 1);
            GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
            this.lumenHistoryValid = true;
        } else {
            tracker.useProgram(bloomTonemapProgram);
            tracker.bindTextureUnit(0, resolvedSrcTex);
            tracker.bindSampler(0, linearId);
            tracker.bindImageTexture(1, postScratchTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_R11F_G11F_B10F);
            GL43C.glDispatchCompute(Math.max(1, (activeWidth + 7) >>> 3), Math.max(1, (activeHeight + 7) >>> 3), 1);
            GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
        }

        GL43C.glCopyImageSubData(
            postScratchTex.id(), GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
            hdrTex, GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
            activeWidth, activeHeight, 1
        );
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    private void bindSsboRange2(int b0, int b1) {
        bindSsboRangeAt2(0, b0, b1);
    }

    private void bindSsboRangeAt2(int first, int b0, int b1) {
        ssboBindScratch[0] = b0;
        ssboBindScratch[1] = b1;
        tracker.bindSsboBases(first, ssboBindScratch, 2);
    }

    private void bindSsboRange6(int b0, int b1, int b2, int b3, int b4, int b5) {
        ssboBindScratch[0] = b0;
        ssboBindScratch[1] = b1;
        ssboBindScratch[2] = b2;
        ssboBindScratch[3] = b3;
        ssboBindScratch[4] = b4;
        ssboBindScratch[5] = b5;
        tracker.bindSsboBases(0, ssboBindScratch, 6);
    }

    private void bindSsboRange7(int b0, int b1, int b2, int b3, int b4, int b5, int b6) {
        ssboBindScratch[0] = b0;
        ssboBindScratch[1] = b1;
        ssboBindScratch[2] = b2;
        ssboBindScratch[3] = b3;
        ssboBindScratch[4] = b4;
        ssboBindScratch[5] = b5;
        ssboBindScratch[6] = b6;
        tracker.bindSsboBases(0, ssboBindScratch, 7);
    }

    private void allocateClusters(
        int sectionId,
        int layerKind,
        int baseQuadOffset,
        int quadCount,
        boolean cutout,
        int faceDir,
        boolean leafCutout,
        boolean computeAabbFromMirror,
        boolean hasExplicitAabb,
        float explicitMinX,
        float explicitMinY,
        float explicitMinZ,
        float explicitMaxX,
        float explicitMaxY,
        float explicitMaxZ
    ) {
        boolean validFaceDir = layerKind == LAYER_1A_AXIS && faceDir >= 0 && faceDir <= 5;
        int clusterFaceDir = validFaceDir ? faceDir : 0;
        int clusterFlags = ClusterMetaLayout.FLAG_ACTIVE
            | (cutout ? ClusterMetaLayout.FLAG_CUTOUT : 0)
            | (validFaceDir ? ClusterMetaLayout.FLAG_HAS_FACE_DIR : 0)
            | (leafCutout ? ClusterMetaLayout.FLAG_LEAF_CUTOUT : 0);

        ensureSectionClusterHeadCapacity(sectionId);
        int remaining = quadCount;
        int cursor = baseQuadOffset;
        while (remaining > 0) {
            int slice = Math.min(remaining, VBufferWord.MAX_LOCAL_PRIMS);
            int clusterIdx = allocateClusterSlot();

            float minX;
            float minY;
            float minZ;
            int extentPack;
            if (!computeAabbFromMirror) {
                if (hasExplicitAabb) {
                    minX = explicitMinX;
                    minY = explicitMinY;
                    minZ = explicitMinZ;
                    extentPack = ClusterMetaLayout.packAabbExtent(
                        explicitMaxX - explicitMinX,
                        explicitMaxY - explicitMinY,
                        explicitMaxZ - explicitMinZ
                    );
                } else {
                    minX = -1.0f;
                    minY = -1.0f;
                    minZ = -1.0f;
                    extentPack = WORKER_STAGED_AABB_EXTENT_PACK;
                }
            } else {
                minX = Float.POSITIVE_INFINITY;
                minY = Float.POSITIVE_INFINITY;
                minZ = Float.POSITIVE_INFINITY;
                float maxX = Float.NEGATIVE_INFINITY;
                float maxY = Float.NEGATIVE_INFINITY;
                float maxZ = Float.NEGATIVE_INFINITY;

                if (layerKind == LAYER_1A_AXIS) {
                    for (int q = 0; q < slice; q++) {
                        long qAddr = axisQuadMirrorPtr + (long) (cursor + q) * PackedAxisQuadLayout.SIZE_BYTES;
                        int w0 = PackedAxisQuadLayout.readPosAndSize(qAddr);
                        int x = PackedAxisQuadLayout.unpackX(w0);
                        int y = PackedAxisQuadLayout.unpackY(w0);
                        int z = PackedAxisQuadLayout.unpackZ(w0);
                        int w = PackedAxisQuadLayout.unpackWidth(w0);
                        int h = PackedAxisQuadLayout.unpackHeight(w0);
                        int fd = PackedAxisQuadLayout.unpackFaceDir(w0);
                        float qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ;
                        if (fd == 0 || fd == 1) {
                            qMinX = x;
                            qMaxX = x + w;
                            qMinZ = z;
                            qMaxZ = z + h;
                            qMinY = qMaxY = (fd == 0) ? y : (y + 1);
                        } else if (fd == 2 || fd == 3) {
                            qMinX = x;
                            qMaxX = x + w;
                            qMinY = y;
                            qMaxY = y + h;
                            qMinZ = qMaxZ = (fd == 2) ? z : (z + 1);
                        } else {
                            qMinZ = z;
                            qMaxZ = z + w;
                            qMinY = y;
                            qMaxY = y + h;
                            qMinX = qMaxX = (fd == 4) ? x : (x + 1);
                        }
                        minX = Math.min(minX, qMinX);
                        minY = Math.min(minY, qMinY);
                        minZ = Math.min(minZ, qMinZ);
                        maxX = Math.max(maxX, qMaxX);
                        maxY = Math.max(maxY, qMaxY);
                        maxZ = Math.max(maxZ, qMaxZ);
                    }
                } else {
                    for (int q = 0; q < slice; q++) {
                        long qAddr = subVoxelQuadMirrorPtr + (long) (cursor + q) * SubVoxelQuadLayout.SIZE_BYTES;
                        float p0x = SubVoxelQuadLayout.readP0X(qAddr);
                        float p0y = SubVoxelQuadLayout.readP0Y(qAddr);
                        float p0z = SubVoxelQuadLayout.readP0Z(qAddr);
                        float e1x = SubVoxelQuadLayout.readE1X(qAddr);
                        float e1y = SubVoxelQuadLayout.readE1Y(qAddr);
                        float e1z = SubVoxelQuadLayout.readE1Z(qAddr);
                        float e2x = SubVoxelQuadLayout.readE2X(qAddr);
                        float e2y = SubVoxelQuadLayout.readE2Y(qAddr);
                        float e2z = SubVoxelQuadLayout.readE2Z(qAddr);
                        float qMinX = p0x + Math.min(0.0f, e1x) + Math.min(0.0f, e2x);
                        float qMinY = p0y + Math.min(0.0f, e1y) + Math.min(0.0f, e2y);
                        float qMinZ = p0z + Math.min(0.0f, e1z) + Math.min(0.0f, e2z);
                        float qMaxX = p0x + Math.max(0.0f, e1x) + Math.max(0.0f, e2x);
                        float qMaxY = p0y + Math.max(0.0f, e1y) + Math.max(0.0f, e2y);
                        float qMaxZ = p0z + Math.max(0.0f, e1z) + Math.max(0.0f, e2z);
                        minX = Math.min(minX, qMinX);
                        minY = Math.min(minY, qMinY);
                        minZ = Math.min(minZ, qMinZ);
                        maxX = Math.max(maxX, qMaxX);
                        maxY = Math.max(maxY, qMaxY);
                        maxZ = Math.max(maxZ, qMaxZ);
                    }
                }
                extentPack = ClusterMetaLayout.packAabbExtent(maxX - minX, maxY - minY, maxZ - minZ);
            }

            long metaAddr = clusterMetaMirrorPtr + (long) clusterIdx * ClusterMetaLayout.SIZE_BYTES;
            int layerAndFlags = ClusterMetaLayout.packLayerAndFlags(layerKind, clusterFaceDir, slice, clusterFlags);
            ClusterMetaLayout.write(metaAddr, layerAndFlags, cursor, sectionId, 0, minX, minY, minZ, extentPack);

            clusterSectionIds[clusterIdx] = sectionId;
            clusterLayerKinds[clusterIdx] = layerKind;
            clusterPrimOffsets[clusterIdx] = cursor;
            clusterPrimCounts[clusterIdx] = slice;
            clusterCutoutFlags[clusterIdx] = cutout;
            clusterLeafCutoutFlags[clusterIdx] = leafCutout;
            clusterActiveFlags[clusterIdx] = true;
            clusterNextInSection[clusterIdx] = sectionFirstCluster[sectionId];
            sectionFirstCluster[sectionId] = clusterIdx;

            if (layerKind == LAYER_1A_AXIS) {
                if (cutout) {
                    cutoutAxisCount += slice;
                } else {
                    opaqueAxisCount += slice;
                }
                if (leafCutout) {
                    leafCutoutAxisCount += slice;
                }
            } else {
                if (cutout) {
                    cutoutSubVoxelCount += slice;
                } else {
                    opaqueSubVoxelCount += slice;
                }
            }

            dirtyClusterSpans.addSpan(clusterIdx, clusterIdx + 1);

            cursor += slice;
            remaining -= slice;
        }
    }

    private int allocateClusterSlot() {
        int slot = clusterSlotAllocator.allocate();
        if (slot == GpuFreeListAllocator.INVALID_INDEX) {
            growClusterBuffers();
            slot = clusterSlotAllocator.allocate();
            if (slot == GpuFreeListAllocator.INVALID_INDEX) {
                throw new IllegalStateException("ClusterMeta capacity exceeded after resize: " + clusterCapacity);
            }
        }
        if (slot >= clusterHighWaterMark) {
            clusterHighWaterMark = slot + 1;
        }
        return slot;
    }

    private long queueDirtyGeometryUploads() {
        long bytes = 0L;
        for (int i = 0; i < dirtyAxisQuadSpans.count(); i++) {
            int start = dirtyAxisQuadSpans.startAt(i);
            int end = dirtyAxisQuadSpans.endAt(i);
            long offset = (long) start * PackedAxisQuadLayout.SIZE_BYTES;
            long len = (long) (end - start) * PackedAxisQuadLayout.SIZE_BYTES;
            stageAndQueue(axisQuadMirrorPtr + offset, axisQuadBuffer, offset, len, PackedAxisQuadLayout.ALIGNMENT);
            bytes += len;
        }
        dirtyAxisQuadSpans.clear();

        for (int i = 0; i < dirtySubVoxelQuadSpans.count(); i++) {
            int start = dirtySubVoxelQuadSpans.startAt(i);
            int end = dirtySubVoxelQuadSpans.endAt(i);
            long offset = (long) start * SubVoxelQuadLayout.SIZE_BYTES;
            long len = (long) (end - start) * SubVoxelQuadLayout.SIZE_BYTES;
            stageAndQueue(subVoxelQuadMirrorPtr + offset, subVoxelQuadBuffer, offset, len, SubVoxelQuadLayout.ALIGNMENT);
            bytes += len;
        }
        dirtySubVoxelQuadSpans.clear();

        for (int i = 0; i < dirtyClusterSpans.count(); i++) {
            int start = dirtyClusterSpans.startAt(i);
            int end = dirtyClusterSpans.endAt(i);
            long metaOffset = (long) start * ClusterMetaLayout.SIZE_BYTES;
            long metaLen = (long) (end - start) * ClusterMetaLayout.SIZE_BYTES;
            stageAndQueue(clusterMetaMirrorPtr + metaOffset, clusterMetaBuffer, metaOffset, metaLen, ClusterMetaLayout.ALIGNMENT);
            bytes += metaLen;
        }
        dirtyClusterSpans.clear();
        return bytes;
    }

    private void growAxisQuadBuffer(int neededQuads) {
        long maxCap = MAX_SSBO_BYTES / PackedAxisQuadLayout.SIZE_BYTES;
        long neededCap = (long) axisQuadCapacity + neededQuads;
        if (neededCap > maxCap) {
            throw new IllegalStateException(
                "AxisQuadBuffer exceeded 128 MB SSBO cap: needed=" + neededCap + ", max=" + maxCap
            );
        }
        int newCap = (int) Math.min(maxCap, Math.max((long) axisQuadCapacity * 2L, neededCap));
        long oldBytes = (long) axisQuadCapacity * PackedAxisQuadLayout.SIZE_BYTES;
        long newBytes = (long) newCap * PackedAxisQuadLayout.SIZE_BYTES;
        axisQuadMirrorPtr = reallocAndZeroTail(axisQuadMirrorPtr, oldBytes, newBytes);
        axisQuadBuffer = growGpuBuffer(axisQuadBuffer, newBytes, "axisQuadBuffer");
        axisQuadAllocator.growCapacity(newCap);
        axisQuadCapacity = newCap;
        ensureCompactedBucketCapacity(newCap);
    }

    private void growSubVoxelQuadBuffer(int neededQuads) {
        long maxCap = MAX_SSBO_BYTES / SubVoxelQuadLayout.SIZE_BYTES;
        long neededCap = (long) subVoxelQuadCapacity + neededQuads;
        if (neededCap > maxCap) {
            throw new IllegalStateException(
                "SubVoxelQuadBuffer exceeded 128 MB SSBO cap: needed=" + neededCap + ", max=" + maxCap
            );
        }
        int newCap = (int) Math.min(maxCap, Math.max((long) subVoxelQuadCapacity * 2L, neededCap));
        long oldBytes = (long) subVoxelQuadCapacity * SubVoxelQuadLayout.SIZE_BYTES;
        long newBytes = (long) newCap * SubVoxelQuadLayout.SIZE_BYTES;
        subVoxelQuadMirrorPtr = reallocAndZeroTail(subVoxelQuadMirrorPtr, oldBytes, newBytes);
        subVoxelQuadBuffer = growGpuBuffer(subVoxelQuadBuffer, newBytes, "subVoxelQuadBuffer");
        subVoxelQuadAllocator.growCapacity(newCap);
        subVoxelQuadCapacity = newCap;
        ensureCompactedBucketCapacity(newCap);
    }

    private void growClusterBuffers() {
        long maxCap = MAX_SSBO_BYTES / ClusterMetaLayout.SIZE_BYTES;
        if (clusterCapacity >= maxCap) {
            throw new IllegalStateException("ClusterMetaBuffer exceeded 128 MB SSBO cap: " + clusterCapacity);
        }
        int newCap = (int) Math.min(maxCap, (long) clusterCapacity * 2L);
        long oldMetaBytes = (long) clusterCapacity * ClusterMetaLayout.SIZE_BYTES;
        long newMetaBytes = (long) newCap * ClusterMetaLayout.SIZE_BYTES;
        clusterMetaMirrorPtr = reallocAndZeroTail(clusterMetaMirrorPtr, oldMetaBytes, newMetaBytes);
        clusterMetaBuffer = growGpuBuffer(clusterMetaBuffer, newMetaBytes, "clusterMetaBuffer");

        long newVisBytes = (long) newCap * 4L;
        visibleClusterBuffer = growGpuBuffer(visibleClusterBuffer, newVisBytes, "visibleClusterBuffer");
        disoccludedCandidatesBuffer = growGpuBuffer(disoccludedCandidatesBuffer, newVisBytes, "disoccludedCandidatesBuffer");
        workQueueBuffer = growGpuBuffer(workQueueBuffer, newVisBytes, "workQueueBuffer");

        int oldCap = clusterCapacity;
        clusterSectionIds = Arrays.copyOf(clusterSectionIds, newCap);
        clusterLayerKinds = Arrays.copyOf(clusterLayerKinds, newCap);
        clusterPrimOffsets = Arrays.copyOf(clusterPrimOffsets, newCap);
        clusterPrimCounts = Arrays.copyOf(clusterPrimCounts, newCap);
        clusterCutoutFlags = Arrays.copyOf(clusterCutoutFlags, newCap);
        clusterLeafCutoutFlags = Arrays.copyOf(clusterLeafCutoutFlags, newCap);
        clusterActiveFlags = Arrays.copyOf(clusterActiveFlags, newCap);
        int[] nextInSection = Arrays.copyOf(clusterNextInSection, newCap);
        Arrays.fill(nextInSection, oldCap, newCap, -1);
        clusterNextInSection = nextInSection;

        clusterSlotAllocator.growCapacity(newCap);
        clusterCapacity = newCap;
    }

    private void ensureSectionClusterHeadCapacity(int sectionId) {
        int requiredLen = Math.max(sectionTable.maxSections() + 1, sectionId + 1);
        if (requiredLen <= sectionFirstCluster.length) {
            return;
        }
        int oldLen = sectionFirstCluster.length;
        int[] next = Arrays.copyOf(sectionFirstCluster, requiredLen);
        Arrays.fill(next, oldLen, requiredLen, -1);
        sectionFirstCluster = next;
    }

    private void ensureCompactedBucketCapacity(int requiredBucketPrims) {
        int maxBucketBySsbo = (int) (MAX_SSBO_BYTES / 16L);
        int clamped = Math.min(maxBucketBySsbo, requiredBucketPrims);
        if (clamped <= bucketCapacity) {
            return;
        }
        int newBucketCap = Math.min(maxBucketBySsbo, Math.max(bucketCapacity * 2, clamped));
        int newTotalCap = newBucketCap * 4;
        long newBytes = (long) newTotalCap * 4L;
        compactedPrimBuffer = growGpuBuffer(compactedPrimBuffer, newBytes, "compactedPrimBuffer");
        bucketCapacity = newBucketCap;
        compactedPrimCapacity = newTotalCap;
    }

    private void ensureSectionVisCapacity() {
        int requiredWords = Math.max(4, (sectionTable.maxSections() + 1 + 31) >>> 5);
        if (requiredWords <= sectionVisWordCapacity) {
            return;
        }
        long oldBytes = (long) sectionVisWordCapacity * 4L;
        long newBytes = (long) requiredWords * 4L;
        sectionVisMirrorPtr = reallocAndZeroTail(sectionVisMirrorPtr, oldBytes, newBytes);
        sectionVisScratchPtr = reallocAndZeroTail(sectionVisScratchPtr, oldBytes, newBytes);
        sectionVisBitsetBuffer = growGpuBuffer(sectionVisBitsetBuffer, newBytes, "sectionVisBitsetBuffer");
        sectionVisWordCapacity = requiredWords;
        sectionVisDirty = true;
    }

    private void ensureStagingRingCapacity() {
        long required = FrameUboLayout.SIZE_BYTES + EnvironmentUboLayout.SIZE_BYTES;
        required += (long) sectionTable.dirtyCount() * SectionInfoLayout.SIZE_BYTES;
        required += lightPool.requiredDirtyStagingBytes();
        required += (long) materialRegistry.dirtyCount() * MaterialEntryLayout.SIZE_BYTES;
        if (useSectionVisMask && sectionVisDirty) {
            required += (long) sectionVisWordCapacity * 4L;
        }
        required += dirtyAxisQuadSpans.totalBytes(PackedAxisQuadLayout.SIZE_BYTES);
        required += dirtySubVoxelQuadSpans.totalBytes(SubVoxelQuadLayout.SIZE_BYTES);
        required += dirtyClusterSpans.totalBytes(ClusterMetaLayout.SIZE_BYTES);
        if (voxelMaskManager.hasDirtySpans()) {
            required += voxelMaskManager.totalBufferBytes() * 2L;
        }
        if (clusteredLightsEnabled || clusteredLightManager.lightCount() > 0) {
            required += ClusteredLightManager.TOTAL_BUFFER_BYTES;
        }
        if (layer2Enabled && layer2Manager.instanceCount() > 0) {
            required += layer2Manager.requiredDirtyStagingBytes();
        }
        if (layer2Enabled && layer3DynamicRing.vertexCount() > 0) {
            required += (long) layer3DynamicRing.vertexCount() * DynamicVertexRing.VERTEX_STRIDE_BYTES;
        }
        if (translucentPassEnabled && translucentManager.countQuads() > 0 && translucentManager.isDirty()) {
            required += translucentManager.requiredBufferBytes();
        }
        required += SHADOW_UBO_BYTES + 4096L;

        long oldSlotBytes = stagingRing.slotCapacityBytes();
        if (required > oldSlotBytes) {
            long newSlotBytes = Math.max(required, oldSlotBytes * 2L);
            ExplicitFlushRingBuffer oldRing = stagingRing;
            if (oldRing.isFrameActive()) {
                oldRing.endFrame();
            }
            retiredStagingRings.add(oldRing);
            stagingRing = new ExplicitFlushRingBuffer(newSlotBytes);
            dmaTransfer = new StagingDmaTransfer(stagingRing);
            bufferResizeCount++;
            if (resizeListener != null) {
                resizeListener.onBufferResized("stagingRing", oldSlotBytes, newSlotBytes);
            }
        }
    }

    private void reclaimRetiredStagingRings() {
        for (int i = retiredStagingRings.size() - 1; i >= 0; i--) {
            ExplicitFlushRingBuffer retired = retiredStagingRings.get(i);
            if (retired.areAllFencesSignaled()) {
                retiredStagingRings.remove(i);
                retired.close();
            }
        }
    }

    private void ensureTileListCapacity(int width, int height) {
        int tilesX = Math.max(1, (width + 7) >>> 3);
        int tilesY = Math.max(1, (height + 7) >>> 3);
        int requiredUints = tilesX * tilesY * 6;
        if (requiredUints <= tileListCapacityUints) {
            return;
        }
        int newCap = Math.max(requiredUints, tileListCapacityUints * 2);
        tileListBuffer.close();
        tileListBuffer = new GlBuffer();
        tileListBuffer.allocateImmutable((long) newCap * 4L, 0);
        tileListBuffer.setLabel("tileListBuffer");
        tileListCapacityUints = newCap;
        tracker.invalidateAll();
    }

    private GlBuffer growGpuBuffer(GlBuffer oldBuf, long newBytes, String bufferName) {
        if (newBytes > MAX_SSBO_BYTES) {
            throw new IllegalStateException(
                bufferName + " requested " + newBytes + " bytes, exceeding 128 MB SSBO cap (" + MAX_SSBO_BYTES + ")"
            );
        }
        long oldBytes = oldBuf.sizeBytes();
        GlBuffer newBuf = new GlBuffer();
        boolean ok = false;
        try {
            newBuf.allocateImmutable(newBytes, 0);
            newBuf.setLabel(bufferName);
            newBuf.copyFrom(oldBuf, 0L, 0L, oldBytes);
            GL42C.glMemoryBarrier(GL42C.GL_BUFFER_UPDATE_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
            ok = true;
        } finally {
            if (!ok) {
                newBuf.close();
            }
        }
        oldBuf.close();
        tracker.invalidateAll();
        bufferResizeCount++;
        if (resizeListener != null) {
            resizeListener.onBufferResized(bufferName, oldBytes, newBytes);
        }
        return newBuf;
    }

    private static long reallocAndZeroTail(long ptr, long oldBytes, long newBytes) {
        long newPtr = MemoryUtil.nmemRealloc(ptr, newBytes);
        if (newPtr == 0L) {
            throw new OutOfMemoryError("Failed to reallocate off-heap mirror buffer to " + newBytes + " bytes");
        }
        if (newBytes > oldBytes) {
            MemoryUtil.memSet(newPtr + oldBytes, 0, newBytes - oldBytes);
        }
        return newPtr;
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
        lastMotionVecTexId = 0;
        lastOctNormalTexId = 0;
        lastVrsMaskTexId = 0;
        lastShadowAoTexId = 0;

        reallocateHiZTextures(width, height);
        computeSpdSchedule(width, height);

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
        boolean p3Active = phase3ResourcesActive();
        boolean p4Active = phase4ForwardActive();
        boolean p5Active = phase5PostActive();
        boolean lumenActive = isLumenPhotorealActive();
        graphExecutor.declareResource(
            TransientResourceSpec.texture2D(RES_HDR_COLOR, width, height, GL30C.GL_R11F_G11F_B10F)
        );
        if (p4Active) {
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_HDR_SNAPSHOT, width, height, GL30C.GL_R11F_G11F_B10F)
            );
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_OIT_ACCUM, width, height, GL30C.GL_RGBA16F)
            );
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_OIT_REVEAL, width, height, GL30C.GL_R8)
            );
            graphExecutor.declareResource(
                TransientResourceSpec.fbo(
                    RES_HDR_FBO,
                    width,
                    height,
                    List.of(
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_COLOR_ATTACHMENT0, RES_HDR_COLOR),
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_DEPTH_ATTACHMENT, RES_DEPTH)
                    )
                )
            );
            graphExecutor.declareResource(
                TransientResourceSpec.fbo(
                    RES_OIT_FBO,
                    width,
                    height,
                    List.of(
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_COLOR_ATTACHMENT0, RES_OIT_ACCUM),
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_COLOR_ATTACHMENT1, RES_OIT_REVEAL),
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_DEPTH_ATTACHMENT, RES_DEPTH)
                    )
                )
            );
        }
        if (p3Active) {
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_MOTION_VEC, width, height, GL30C.GL_RG16F)
            );
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_OCT_NORMAL, width, height, GL30C.GL_RG16F)
            );
            int vrsW = Math.max(1, (width + 7) >>> 3);
            int vrsH = Math.max(1, (height + 7) >>> 3);
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_VRS_MASK, vrsW, vrsH, GL30C.GL_R8UI)
            );
            graphExecutor.declareResource(
                TransientResourceSpec.texture2D(RES_SHADOW_AO, width, height, GL30C.GL_RG16F)
            );
        }

        RenderGraphDag dag = new RenderGraphDag()
            .addPass(new RenderGraphPass(
                PASS_2A_CULL,
                Set.of(),
                Set.of(RES_VISIBLE_CLUSTERS, RES_DISOCCLUDED_CANDS, RES_WORK_QUEUE, RES_INDIRECT_COUNT),
                false,
                7,
                1
            ))
            .addPass(new RenderGraphPass(
                PASS_2A_COMPACT,
                Set.of(RES_WORK_QUEUE, RES_INDIRECT_COUNT),
                Set.of(RES_COMPACTED_PRIMS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                false,
                6,
                0
            ))
            .addPass(new RenderGraphPass(
                PASS_3A_OPAQUE,
                Set.of(RES_VISIBLE_CLUSTERS, RES_COMPACTED_PRIMS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                Set.of(RES_VBUFFER, RES_DEPTH, RES_VBUFFER_FBO),
                false,
                6,
                0
            ))
            .addPass(new RenderGraphPass(
                PASS_2B_HIZ,
                Set.of(RES_DEPTH, RES_DRAW_INDIRECT),
                Set.of(RES_CURR_HIZ),
                false,
                0,
                7
            ))
            .addPass(new RenderGraphPass(
                PASS_2B_CULL,
                Set.of(RES_CURR_HIZ, RES_DISOCCLUDED_CANDS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                Set.of(RES_VISIBLE_CLUSTERS, RES_WORK_QUEUE, RES_INDIRECT_COUNT),
                false,
                6,
                1
            ))
            .addPass(new RenderGraphPass(
                PASS_2B_COMPACT,
                Set.of(RES_WORK_QUEUE, RES_INDIRECT_COUNT),
                Set.of(RES_COMPACTED_PRIMS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                false,
                6,
                0
            ))
            .addPass(new RenderGraphPass(
                PASS_3A_OPAQUE_2B,
                Set.of(RES_VISIBLE_CLUSTERS, RES_COMPACTED_PRIMS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                Set.of(RES_VBUFFER, RES_DEPTH, RES_VBUFFER_FBO),
                false,
                6,
                0
            ))
            .addPass(new RenderGraphPass(
                PASS_END_HIZ,
                Set.of(RES_DEPTH, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                Set.of(RES_CURR_HIZ),
                true,
                0,
                7
            ))
            .addPass(new RenderGraphPass(
                PASS_3B_CUTOUT,
                Set.of(RES_VISIBLE_CLUSTERS, RES_COMPACTED_PRIMS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT, RES_CURR_HIZ),
                Set.of(RES_VBUFFER, RES_DEPTH, RES_VBUFFER_FBO),
                false,
                7,
                0
            ))
            .addPass(new RenderGraphPass(
                PASS_4_TILE_CLASSIFY,
                Set.of(RES_VBUFFER, RES_DEPTH, RES_VISIBLE_CLUSTERS),
                Set.of(RES_TILE_LISTS, RES_HDR_COLOR),
                false,
                7,
                3
            ));

        if (p3Active) {
            dag.addPass(new RenderGraphPass(
                    PASS_4A_MOTION_VRS,
                    Set.of(RES_VBUFFER, RES_DEPTH, RES_VISIBLE_CLUSTERS),
                    Set.of(RES_MOTION_VEC, RES_OCT_NORMAL, RES_VRS_MASK),
                    false,
                    5,
                    5
                ))
                .addPass(new RenderGraphPass(
                    PASS_5A_LIGHT_CULL,
                    Set.of(RES_DEPTH),
                    Set.of(RES_LIGHT_CLUSTERS),
                    false,
                    1,
                    0
                ))
                .addPass(new RenderGraphPass(
                    PASS_5B_SHADOW_MAP,
                    Set.of(RES_VISIBLE_CLUSTERS, RES_COMPACTED_PRIMS, RES_DRAW_INDIRECT, RES_INDIRECT_COUNT),
                    Set.of(RES_SHADOW_MAP_READY),
                    false,
                    7,
                    0
                ))
                .addPass(new RenderGraphPass(
                    PASS_5A_HYBRID_SHADOW,
                    Set.of(RES_DEPTH, RES_OCT_NORMAL, RES_SHADOW_MAP_READY),
                    Set.of(RES_SHADOW_AO),
                    false,
                    3,
                    5
                ));
            if (lumenActive) {
                dag.addPass(new RenderGraphPass(
                    PASS_5C_LUMEN_GI,
                    Set.of(RES_DEPTH, RES_OCT_NORMAL, RES_MOTION_VEC, RES_SHADOW_AO),
                    Set.of(RES_SHADOW_AO),
                    false,
                    4,
                    8
                ));
            }
        }

        dag.addPass(new RenderGraphPass(
            PASS_6A_RESOLVE,
            p3Active
                ? Set.of(RES_VBUFFER, RES_DEPTH, RES_VISIBLE_CLUSTERS, RES_TILE_LISTS, RES_SHADOW_AO)
                : Set.of(RES_VBUFFER, RES_DEPTH, RES_VISIBLE_CLUSTERS, RES_TILE_LISTS),
            Set.of(RES_HDR_COLOR),
            false,
            8,
            p3Active ? (lumenActive ? 15 : 12) : 11
        ));

        if (p3Active) {
            dag.addPass(new RenderGraphPass(
                PASS_6C_LIGHT_APPLY,
                Set.of(RES_HDR_COLOR, RES_DEPTH, RES_OCT_NORMAL, RES_LIGHT_CLUSTERS),
                Set.of(RES_HDR_COLOR),
                false,
                1,
                3
            ));
        }

        if (p5Active) {
            boolean customSkyActive = isCustomSkyActive();
            dag.addPass(new RenderGraphPass(
                PASS_7_PHASE5_ATMOS_CLIPMAP,
                customSkyActive
                    ? Set.of(RES_HDR_COLOR, RES_DEPTH, RES_MOTION_VEC)
                    : Set.of(RES_HDR_COLOR, RES_DEPTH),
                Set.of(RES_HDR_COLOR),
                false,
                1,
                lumenActive ? 7 : 6
            ));
        }

        if (p4Active) {
            dag.addPass(new RenderGraphPass(
                PASS_8_FORWARD_PHASE4,
                Set.of(RES_HDR_COLOR, RES_DEPTH),
                Set.of(RES_HDR_COLOR, RES_DEPTH, RES_HDR_SNAPSHOT, RES_OIT_ACCUM, RES_OIT_REVEAL, RES_HDR_FBO, RES_OIT_FBO),
                false,
                5,
                3
            ));
        }

        if (lumenActive && p3Active && p5Active) {
            dag.addPass(new RenderGraphPass(
                PASS_8B_LUMEN_FROXEL,
                Set.of(RES_HDR_COLOR, RES_DEPTH),
                Set.of(RES_HDR_COLOR),
                false,
                3,
                5
            ));
        }

        if (p5Active && (taauDrsEnabled || lumenActive)) {
            dag.addPass(new RenderGraphPass(
                PASS_9A_PHASE5_TAAU_BLOOM,
                Set.of(RES_HDR_COLOR, RES_MOTION_VEC),
                Set.of(RES_HDR_COLOR),
                false,
                lumenActive ? 1 : 0,
                5
            ));
        }

        dag.addPass(new RenderGraphPass(
            PASS_9_COMPOSITE,
            p3Active
                ? Set.of(
                    RES_HDR_COLOR,
                    RES_VBUFFER,
                    RES_DEPTH,
                    RES_VISIBLE_CLUSTERS,
                    RES_MOTION_VEC,
                    RES_OCT_NORMAL,
                    RES_VRS_MASK,
                    RES_SHADOW_AO
                )
                : Set.of(RES_HDR_COLOR, RES_VBUFFER, RES_DEPTH, RES_VISIBLE_CLUSTERS),
            Set.of(RES_VANILLA_TARGET),
            true,
            7,
            p3Active ? 4 : 0
        ));

        graphExecutor.registerPass(
            PASS_2A_CULL,
            List.of(
                ResourceAccess.write(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_DISOCCLUDED_CANDS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_WORK_QUEUE, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO)
            ),
            this::executePass2aCull
        );
        graphExecutor.registerPass(
            PASS_2A_COMPACT,
            List.of(
                ResourceAccess.read(RES_WORK_QUEUE, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_COMPACTED_PRIMS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO)
            ),
            this::executePass2aCompact
        );
        graphExecutor.registerPass(
            PASS_3A_OPAQUE,
            List.of(
                ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_COMPACTED_PRIMS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.write(RES_VBUFFER, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                ResourceAccess.write(RES_VBUFFER_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
            ),
            this::executePass3aOpaque
        );
        graphExecutor.registerPass(
            PASS_2B_HIZ,
            List.of(
                ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.write(RES_CURR_HIZ, ResourceAccess.ResourceStage.IMAGE)
            ),
            this::executePass2bHiZ
        );
        graphExecutor.registerPass(
            PASS_2B_CULL,
            List.of(
                ResourceAccess.read(RES_CURR_HIZ, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_DISOCCLUDED_CANDS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_WORK_QUEUE, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO)
            ),
            this::executePass2bCull
        );
        graphExecutor.registerPass(
            PASS_2B_COMPACT,
            List.of(
                ResourceAccess.read(RES_WORK_QUEUE, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_COMPACTED_PRIMS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.SSBO)
            ),
            this::executePass2bCompact
        );
        graphExecutor.registerPass(
            PASS_3A_OPAQUE_2B,
            List.of(
                ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_COMPACTED_PRIMS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.write(RES_VBUFFER, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                ResourceAccess.write(RES_VBUFFER_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
            ),
            this::executePass3aOpaque2b
        );
        graphExecutor.registerPass(
            PASS_END_HIZ,
            List.of(
                ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.write(RES_CURR_HIZ, ResourceAccess.ResourceStage.IMAGE)
            ),
            this::executePassEndHiZ
        );
        graphExecutor.registerPass(
            PASS_3B_CUTOUT,
            List.of(
                ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_COMPACTED_PRIMS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.write(RES_VBUFFER, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                ResourceAccess.write(RES_VBUFFER_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
            ),
            this::executePass3bCutout
        );
        if (p3Active) {
            graphExecutor.registerPass(
                PASS_4A_MOTION_VRS,
                List.of(
                    ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.write(RES_MOTION_VEC, ResourceAccess.ResourceStage.IMAGE),
                    ResourceAccess.write(RES_OCT_NORMAL, ResourceAccess.ResourceStage.IMAGE),
                    ResourceAccess.write(RES_VRS_MASK, ResourceAccess.ResourceStage.IMAGE)
                ),
                this::executePass4aMotionVrs
            );
        }
        graphExecutor.registerPass(
            PASS_4_TILE_CLASSIFY,
            List.of(
                ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_TILE_LISTS, ResourceAccess.ResourceStage.SSBO),
                ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
            ),
            this::executePass4TileClassify
        );
        if (p3Active) {
            graphExecutor.registerPass(
                PASS_5A_LIGHT_CULL,
                List.of(
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write(RES_LIGHT_CLUSTERS, ResourceAccess.ResourceStage.SSBO)
                ),
                this::executePass5aLightCull
            );
            graphExecutor.registerPass(
                PASS_5B_SHADOW_MAP,
                List.of(
                    ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.read(RES_COMPACTED_PRIMS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.read(RES_DRAW_INDIRECT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                    ResourceAccess.read(RES_INDIRECT_COUNT, ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                    ResourceAccess.write(RES_SHADOW_MAP_READY, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT)
                ),
                this::executePass5bShadowMap
            );
            graphExecutor.registerPass(
                PASS_5A_HYBRID_SHADOW,
                List.of(
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_OCT_NORMAL, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_SHADOW_MAP_READY, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write(RES_SHADOW_AO, ResourceAccess.ResourceStage.IMAGE)
                ),
                this::executePass5aHybridShadow
            );
            if (lumenActive) {
                graphExecutor.registerPass(
                    PASS_5C_LUMEN_GI,
                    List.of(
                        ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.read(RES_OCT_NORMAL, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.read(RES_MOTION_VEC, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.read(RES_SHADOW_AO, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.write(RES_SHADOW_AO, ResourceAccess.ResourceStage.IMAGE)
                    ),
                    this::executePass5cLumenGi
                );
            }
        }
        graphExecutor.registerPass(
            PASS_6A_RESOLVE,
            p3Active
                ? List.of(
                    ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.read(RES_TILE_LISTS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.read(RES_SHADOW_AO, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
                )
                : List.of(
                    ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.read(RES_TILE_LISTS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
                ),
            this::executePass6aResolve
        );
        if (p3Active) {
            graphExecutor.registerPass(
                PASS_6C_LIGHT_APPLY,
                List.of(
                    ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_OCT_NORMAL, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_LIGHT_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
                ),
                this::executePass6cLightApply
            );
        }
        if (p5Active) {
            boolean customSkyActive = isCustomSkyActive();
            graphExecutor.registerPass(
                PASS_7_PHASE5_ATMOS_CLIPMAP,
                customSkyActive
                    ? List.of(
                        ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE),
                        ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.read(RES_MOTION_VEC, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
                    )
                    : List.of(
                        ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE),
                        ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                        ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
                    ),
                this::executePass7Phase5AtmosAndClipmap
            );
        }
        if (p4Active) {
            graphExecutor.registerPass(
                PASS_8_FORWARD_PHASE4,
                List.of(
                    ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                    ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                    ResourceAccess.write(RES_DEPTH, ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                    ResourceAccess.write(RES_HDR_SNAPSHOT, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write(RES_OIT_ACCUM, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                    ResourceAccess.write(RES_OIT_REVEAL, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                    ResourceAccess.write(RES_HDR_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                    ResourceAccess.write(RES_OIT_FBO, ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
                ),
                this::executePass8ForwardPhase4
            );
        }
        if (lumenActive && p3Active && p5Active) {
            graphExecutor.registerPass(
                PASS_8B_LUMEN_FROXEL,
                List.of(
                    ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.IMAGE)
                ),
                this::executePass8bLumenFroxel
            );
        }
        if (p5Active && (taauDrsEnabled || lumenActive)) {
            graphExecutor.registerPass(
                PASS_9A_PHASE5_TAAU_BLOOM,
                List.of(
                    ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_MOTION_VEC, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write(RES_HDR_COLOR, ResourceAccess.ResourceStage.TEXTURE_FETCH)
                ),
                this::executePass9aPhase5TaauAndBloom
            );
        }
        graphExecutor.registerPass(
            PASS_9_COMPOSITE,
            p3Active
                ? List.of(
                    ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO),
                    ResourceAccess.read(RES_MOTION_VEC, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_OCT_NORMAL, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VRS_MASK, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_SHADOW_AO, ResourceAccess.ResourceStage.TEXTURE_FETCH)
                )
                : List.of(
                    ResourceAccess.read(RES_HDR_COLOR, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VBUFFER, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_DEPTH, ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read(RES_VISIBLE_CLUSTERS, ResourceAccess.ResourceStage.SSBO)
                ),
            this::executePass9Composite
        );

        graphExecutor.compile(dag, Set.of(RES_VANILLA_TARGET));
    }

    private void reallocateHiZTextures(int width, int height) {
        deleteTextureViews(prevHiZLevelViews);
        deleteTextureViews(currHiZLevelViews);
        prevHiZLevelViews = new int[0];
        currHiZLevelViews = new int[0];
        if (prevHiZTex != null) {
            prevHiZTex.close();
        }
        if (currHiZTex != null) {
            currHiZTex.close();
        }
        this.hiZWidth = Math.max(1, width >>> 1);
        this.hiZHeight = Math.max(1, height >>> 1);
        this.hiZMipLevels = 1 + (31 - Integer.numberOfLeadingZeros(Math.max(this.hiZWidth, this.hiZHeight)));
        this.prevHiZTex = createHiZTexture(this.hiZWidth, this.hiZHeight, hiZMipLevels, "prevHiZTex");
        this.currHiZTex = createHiZTexture(this.hiZWidth, this.hiZHeight, hiZMipLevels, "currHiZTex");
        this.prevHiZLevelViews = createSingleLevelViews(this.prevHiZTex.id(), hiZMipLevels, "prevHiZTex_mip");
        this.currHiZLevelViews = createSingleLevelViews(this.currHiZTex.id(), hiZMipLevels, "currHiZTex_mip");
        this.hasPrevHiZ = false;
        this.staticFrameStreak = 0;
        this.hasPrevCameraSnapshot = false;
    }

    private static int[] createSingleLevelViews(int parentTexId, int levels, String labelPrefix) {
        int[] views = new int[levels];
        for (int lvl = 0; lvl < levels; lvl++) {
            int viewId = GL11C.glGenTextures();
            GL43C.glTextureView(viewId, GL11C.GL_TEXTURE_2D, parentTexId, GL30C.GL_R32F, lvl, 1, 0, 1);
            GL45C.glTextureParameteri(viewId, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL45C.glTextureParameteri(viewId, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL45C.glTextureParameteri(viewId, GL12C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL45C.glTextureParameteri(viewId, GL12C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
            GlDebugLabels.labelTexture(viewId, labelPrefix + lvl);
            views[lvl] = viewId;
        }
        return views;
    }

    private static void deleteTextureViews(int[] views) {
        if (views == null) {
            return;
        }
        for (int viewId : views) {
            if (viewId != 0) {
                GL11C.glDeleteTextures(viewId);
            }
        }
    }

    private boolean isCameraChanged(CameraRelativeFrameState state) {
        if (!hasPrevCameraSnapshot) {
            return true;
        }
        if (state.camBlockX() != prevStaticCamBlockX
            || state.camBlockY() != prevStaticCamBlockY
            || state.camBlockZ() != prevStaticCamBlockZ
            || Float.floatToRawIntBits(state.camFracX()) != Float.floatToRawIntBits(prevStaticCamFracX)
            || Float.floatToRawIntBits(state.camFracY()) != Float.floatToRawIntBits(prevStaticCamFracY)
            || Float.floatToRawIntBits(state.camFracZ()) != Float.floatToRawIntBits(prevStaticCamFracZ)) {
            return true;
        }
        float[] currVp = state.currViewProj();
        for (int i = 0; i < 16; i++) {
            if (Float.floatToRawIntBits(currVp[i]) != Float.floatToRawIntBits(prevStaticCurrViewProj[i])) {
                return true;
            }
        }
        return false;
    }

    private void snapshotStaticCameraState(CameraRelativeFrameState state) {
        this.prevStaticCamBlockX = state.camBlockX();
        this.prevStaticCamBlockY = state.camBlockY();
        this.prevStaticCamBlockZ = state.camBlockZ();
        this.prevStaticCamFracX = state.camFracX();
        this.prevStaticCamFracY = state.camFracY();
        this.prevStaticCamFracZ = state.camFracZ();
        System.arraycopy(state.currViewProj(), 0, this.prevStaticCurrViewProj, 0, 16);
        this.hasPrevCameraSnapshot = true;
    }

    public int staticFrameStreak() {
        return staticFrameStreak;
    }

    private GlTexture2D createHiZTexture(int width, int height, int levels, String label) {
        GlTexture2D tex = new GlTexture2D();
        tex.allocateImmutable(levels, GL30C.GL_R32F, width, height);
        tex.setFilter(GL11C.GL_NEAREST_MIPMAP_NEAREST, GL11C.GL_NEAREST);
        tex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
        tex.setLabel(label);
        clearFloatScratch.position(0).limit(1);
        for (int m = 0; m < levels; m++) {
            GL45C.glClearTexImage(tex.id(), m, GL11C.GL_RED, GL11C.GL_FLOAT, clearFloatScratch);
        }
        return tex;
    }

    private void computeSpdSchedule(int width, int height) {
        Arrays.fill(spdStepSrcViewMips, 0);
        Arrays.fill(spdStepDstBaseMips, 0);
        Arrays.fill(spdStepNumOutMips, 0);
        Arrays.fill(spdStepSrcWidths, 0);
        Arrays.fill(spdStepSrcHeights, 0);
        Arrays.fill(spdStepPackedGroups, 0);
        spdStepCount = 0;

        int dstMip = 0;
        while (dstMip < hiZMipLevels && spdStepCount < 4) {
            int srcMip = dstMip - 1;
            int srcW = dstMip == 0 ? width : Math.max(1, hiZWidth >> srcMip);
            int srcH = dstMip == 0 ? height : Math.max(1, hiZHeight >> srcMip);
            int remaining = hiZMipLevels - dstMip;
            int stepMips = Math.min(6, remaining);

            if (srcW > 64 || srcH > 64) {
                for (int m = 2; m <= stepMips; m++) {
                    int prevW = Math.max(1, srcW >> (m - 1));
                    int prevH = Math.max(1, srcH >> (m - 1));
                    int dstW = Math.max(1, prevW >> 1);
                    int dstH = Math.max(1, prevH >> 1);
                    int tileW = 32 >> (m - 1);
                    boolean crossX = srcW > 64 && (prevW & 1) != 0 && (dstW % tileW) == 0 && (dstW * 2 < prevW);
                    boolean crossY = srcH > 64 && (prevH & 1) != 0 && (dstH % tileW) == 0 && (dstH * 2 < prevH);
                    if (crossX || crossY) {
                        stepMips = m - 1;
                        break;
                    }
                }
            }

            spdStepSrcViewMips[spdStepCount] = srcMip;
            spdStepDstBaseMips[spdStepCount] = dstMip;
            spdStepNumOutMips[spdStepCount] = stepMips;
            spdStepSrcWidths[spdStepCount] = srcW;
            spdStepSrcHeights[spdStepCount] = srcH;
            int gx = (srcW + 63) >>> 6;
            int gy = (srcH + 63) >>> 6;
            spdStepPackedGroups[spdStepCount] = (gx & 0xFFFF) | ((gy & 0xFFFF) << 16);
            spdStepCount++;
            dstMip += stepMips;
        }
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

    public WorldEnvironmentState environmentState() {
        return environmentState;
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

    public int allocatedAxisQuadCount() {
        return axisQuadAllocator.allocatedUnits();
    }

    public int allocatedSubVoxelQuadCount() {
        return subVoxelQuadAllocator.allocatedUnits();
    }

    public int allocatedClusterCount() {
        return clusterSlotAllocator.allocatedCount();
    }

    public int axisQuadCapacity() {
        return axisQuadCapacity;
    }

    public int subVoxelQuadCapacity() {
        return subVoxelQuadCapacity;
    }

    public int clusterCapacity() {
        return clusterCapacity;
    }

    public long stagingSlotCapacityBytes() {
        return stagingRing.slotCapacityBytes();
    }

    public int bufferResizeCount() {
        return bufferResizeCount;
    }

    public long lastFrameDmaBytes() {
        return lastFrameDmaBytes;
    }

    public int lastVisibleSectionCount() {
        return lastVisibleSectionCount;
    }

    public int loadedSectionCount() {
        return sectionTable.loadedSectionCount();
    }

    public GlBuffer drawIndirectBuffer() {
        return drawIndirectBuffer;
    }

    public GlBuffer indirectCountBuffer() {
        return indirectCountBuffer;
    }

    public GlBuffer visibleClusterBuffer() {
        return visibleClusterBuffer;
    }

    public GlBuffer compactedPrimBuffer() {
        return compactedPrimBuffer;
    }

    public GlBuffer disoccludedCandidatesBuffer() {
        return disoccludedCandidatesBuffer;
    }

    public int prevHiZTexId() {
        return prevHiZTex != null ? prevHiZTex.id() : 0;
    }

    public int currHiZTexId() {
        return currHiZTex != null ? currHiZTex.id() : 0;
    }

    public int hiZMipLevels() {
        return hiZMipLevels;
    }

    public boolean isSubgroupCompactionActive() {
        return subgroupCompactionActive;
    }

    public int lastOpaque2aDraws() {
        return lastOpaque2aDraws;
    }

    public int lastCutout2aDraws() {
        return lastCutout2aDraws;
    }

    public int lastOpaque2bDraws() {
        return lastOpaque2bDraws;
    }

    public int lastCutout2bDraws() {
        return lastCutout2bDraws;
    }

    public int lastTotalVisClusterCount() {
        return lastTotalVisClusterCount;
    }

    public int lastPass2aVisCount() {
        return lastPass2aVisCount;
    }

    public int lastPass2bVisCount() {
        return lastPass2bVisCount;
    }

    public int lastDisoccludedCandCount() {
        return lastDisoccludedCandCount;
    }

    public int lastVisibleOverflowCount() {
        return lastVisibleOverflowCount;
    }

    public boolean lastEndHiZSkipped() {
        return lastEndHiZSkipped;
    }

    public int lastPass2aTotalPrims() {
        return lastPass2aTotalPrims;
    }

    public int lastPass2bTotalPrims() {
        return lastPass2bTotalPrims;
    }

    public int lastPass2aCutoutPrims() {
        return lastPass2aCutoutPrims;
    }

    public int lastPass2bCutoutPrims() {
        return lastPass2bCutoutPrims;
    }

    public int lastPass2bOpaquePrims() {
        return lastPass2bOpaquePrims;
    }

    public long lastDefragOrResizeNs() {
        return lastDefragOrResizeNs;
    }

    public long lastFenceWaitNs() {
        return lastFenceWaitNs;
    }

    public long lastGpuDispatchNs() {
        return lastGpuDispatchNs;
    }

    public int lastFrameResizes() {
        return lastFrameResizes;
    }

    public double getLastSortTimeMs(int passIdx) {
        String prepName = passIdx == 0 ? SUB_PREP_1 : SUB_PREP_2;
        String finName = passIdx == 0 ? SUB_FIN_1 : SUB_FIN_2;
        double prepMs = profiler.getLastPassTimeMs(prepName);
        double finMs = profiler.getLastPassTimeMs(finName);
        if (prepMs < 0.0 && finMs < 0.0) {
            return -1.0;
        }
        return Math.max(0.0, prepMs) + Math.max(0.0, finMs);
    }

    public WorkerStagingPool workerStagingPool() {
        return workerStagingPool;
    }

    public long stagingEpoch() {
        return workerStagingPool.epoch();
    }

    public long defragMoveCount() {
        return defragMoveCount;
    }

    public int lastIdleDefragMoves() {
        return lastIdleDefragMoves;
    }

    public boolean isDefragExhausted() {
        return defragExhausted;
    }

    public int retiredStagingRingCount() {
        return retiredStagingRings.size();
    }

    public int axisQuadFreeSegmentCount() {
        return axisQuadAllocator.freeSegmentCount();
    }

    public int subVoxelQuadFreeSegmentCount() {
        return subVoxelQuadAllocator.freeSegmentCount();
    }

    public int leafCutoutAxisQuadCount() {
        return leafCutoutAxisCount;
    }

    public int lastCulledBackfaceCount() {
        return lastCulledBackfaceCount;
    }

    public int lastPromotedLeafQuadCount() {
        return lastPromotedLeafQuadCount;
    }

    public int lastTotalLeafQuadCount() {
        return lastTotalLeafQuadCount;
    }

    public boolean isSectionLoaded(int secX, int secY, int secZ) {
        ensureOpen();
        return sectionTable.getSectionId(secX, secY, secZ) != SectionTableManager.UNLOADED_SECTION_ID;
    }

    public void updateSectionLight(int sectionId, byte[] voxel4096, int camSecX, int camSecY, int camSecZ) {
        ensureOpen();
        lightPool.updateSectionLight(sectionId, voxel4096, camSecX, camSecY, camSecZ);
    }

    public void updateUniformSectionLight(int sectionId, int skyLight, int blockLight) {
        ensureOpen();
        lightPool.setUniformSectionLight(sectionId, skyLight, blockLight);
    }

    public void updateVoxelLight(
        int sectionId,
        int lx,
        int ly,
        int lz,
        int skyLight,
        int blockLight,
        int camSecX,
        int camSecY,
        int camSecZ
    ) {
        ensureOpen();
        lightPool.updateVoxelLight(sectionId, lx, ly, lz, skyLight, blockLight, camSecX, camSecY, camSecZ);
    }

    public SparseLightPoolManager lightPool() {
        return lightPool;
    }

    public int allocatedLightPages() {
        return lightPool.allocatedLightPages();
    }

    public int maxLightPages() {
        return lightPool.maxLightPages();
    }

    public long lightEvictionCount() {
        return lightPool.lightEvictionCount();
    }

    public long lightUpdateCount() {
        return lightPool.lightUpdateCount();
    }

    public int sectionGridTexId() {
        return sectionGridTex.id();
    }

    public GlBuffer sparseLightPoolBuffer() {
        return sparseLightPoolBuffer;
    }

    public double lastPass4TimeMs() {
        return profiler.getLastPassTimeMs(PASS_4_TILE_CLASSIFY);
    }

    public double lastPass8Layer2Ms() {
        return profiler.getLastPassTimeMs(SUB_P8_L2);
    }

    private static final class DirtySpanList {
        private final int[] starts = new int[MAX_DIRTY_SPANS];
        private final int[] ends = new int[MAX_DIRTY_SPANS];
        private int count;

        boolean isEmpty() {
            return count == 0;
        }

        void addSpan(int start, int end) {
            if (end <= start) {
                return;
            }
            int mergedIdx = -1;
            for (int i = 0; i < count; i++) {
                if (start <= ends[i] && end >= starts[i]) {
                    if (mergedIdx < 0) {
                        starts[i] = Math.min(starts[i], start);
                        ends[i] = Math.max(ends[i], end);
                        start = starts[i];
                        end = ends[i];
                        mergedIdx = i;
                    } else {
                        starts[mergedIdx] = Math.min(starts[mergedIdx], starts[i]);
                        ends[mergedIdx] = Math.max(ends[mergedIdx], ends[i]);
                        start = starts[mergedIdx];
                        end = ends[mergedIdx];
                        int last = --count;
                        if (i != last) {
                            starts[i] = starts[last];
                            ends[i] = ends[last];
                        }
                        i--;
                    }
                }
            }
            if (mergedIdx >= 0) {
                return;
            }
            if (count < MAX_DIRTY_SPANS) {
                starts[count] = start;
                ends[count] = end;
                count++;
            } else {
                int last = count - 1;
                starts[last] = Math.min(starts[last], start);
                ends[last] = Math.max(ends[last], end);
            }
        }

        int count() {
            return count;
        }

        int startAt(int index) {
            return starts[index];
        }

        int endAt(int index) {
            return ends[index];
        }

        long totalBytes(int strideBytes) {
            long total = 0L;
            for (int i = 0; i < count; i++) {
                total += (long) (ends[i] - starts[i]) * strideBytes;
            }
            return total;
        }

        void clear() {
            count = 0;
        }
    }

    private static GlslPreprocessor createClasspathPreprocessor(LoadedShaderPack pack) {
        ClassLoader cl = MvpRenderPipeline.class.getClassLoader();
        return new GlslPreprocessor((currentFile, includePath) -> {
            String normalized = includePath.replace('\\', '/');
            if (pack != null) {
                if (normalized.startsWith("shaderpack/")) {
                    String sub = normalized.substring("shaderpack/".length());
                    String packContent = pack.resolveShaderpackInclude(sub);
                    if (packContent != null) {
                        return new GlslPreprocessor.ResolvedInclude("shaderpack/" + sub, packContent);
                    }
                } else if (currentFile != null && currentFile.startsWith("shaderpack/")) {
                    String trimmed = normalized.startsWith("/") ? normalized.substring(1) : normalized;
                    String packContent = pack.resolveShaderpackInclude(trimmed);
                    if (packContent != null) {
                        return new GlslPreprocessor.ResolvedInclude("shaderpack/" + trimmed, packContent);
                    }
                }
            }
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
        return compileGraphicsShader(compiler, cache, vertPath, fragPath, Collections.emptyMap(), requestFp16);
    }

    private static int compileGraphicsShader(
        GlShaderCompiler compiler,
        ProgramBinaryCache cache,
        String vertPath,
        String fragPath,
        Map<String, String> defines,
        boolean requestFp16
    ) throws IOException {
        ClassLoader cl = MvpRenderPipeline.class.getClassLoader();
        String vertSrc = readRequiredResource(cl, vertPath);
        String fragSrc = readRequiredResource(cl, fragPath);
        Map<String, String> effectiveDefines = defines != null ? defines : Collections.emptyMap();
        if (cache != null) {
            return compiler.compileGraphicsCached(
                cache,
                vertPath,
                vertSrc,
                fragPath,
                fragSrc,
                effectiveDefines,
                requestFp16
            );
        }
        return compiler.compileGraphics(vertPath, vertSrc, fragPath, fragSrc, effectiveDefines, requestFp16);
    }

    private static int compileComputeShader(
        GlShaderCompiler compiler,
        ProgramBinaryCache cache,
        String compPath,
        boolean requestFp16,
        boolean requestSubgroup
    ) throws IOException {
        return compileComputeShader(compiler, cache, compPath, Collections.emptyMap(), requestFp16, requestSubgroup);
    }

    private static int compileComputeShader(
        GlShaderCompiler compiler,
        ProgramBinaryCache cache,
        String compPath,
        Map<String, String> defines,
        boolean requestFp16,
        boolean requestSubgroup
    ) throws IOException {
        ClassLoader cl = MvpRenderPipeline.class.getClassLoader();
        String compSrc = readRequiredResource(cl, compPath);
        if (cache != null) {
            return compiler.compileComputeCached(
                cache,
                compPath,
                compSrc,
                defines,
                requestFp16,
                requestSubgroup
            );
        }
        return compiler.compileCompute(compPath, compSrc, defines, requestFp16, requestSubgroup);
    }

    private static String readRequiredResource(ClassLoader cl, String path) throws IOException {
        String text = readClasspathResource(cl, path);
        if (text == null) {
            throw new IOException("Missing shader resource on classpath: " + path);
        }
        return text;
    }

    private long copyWorkerStagingSlice(int idx) {
        long srcOffset = workerCopySrcOffsets[idx];
        long dstOffset = workerCopyDstOffsets[idx];
        long byteLength = workerCopyByteLengths[idx];
        GlBuffer dstBuf = workerCopyLayerKinds[idx] == LAYER_1A_AXIS ? axisQuadBuffer : subVoxelQuadBuffer;
        long srcCap = workerStagingPool.totalCapacityBytes();
        long dstCap = dstBuf.sizeBytes();
        if (srcOffset < 0L || byteLength < 0L || srcOffset > srcCap || byteLength > srcCap - srcOffset) {
            throw new IndexOutOfBoundsException(
                "Worker staging copy source [" + srcOffset + ", " + (srcOffset + byteLength)
                    + ") exceeds WorkerStagingPool capacity " + srcCap
            );
        }
        if (dstOffset < 0L || dstOffset > dstCap || byteLength > dstCap - dstOffset) {
            throw new IndexOutOfBoundsException(
                "Worker staging copy destination [" + dstOffset + ", " + (dstOffset + byteLength)
                    + ") exceeds destination buffer capacity " + dstCap
            );
        }
        if (byteLength > 0L) {
            GL45C.glCopyNamedBufferSubData(
                workerStagingPool.bufferId(),
                dstBuf.id(),
                srcOffset,
                dstOffset,
                byteLength
            );
        }
        return byteLength;
    }

    private static void validateIndirectMultiDraw(
        GlBuffer cmdBuffer,
        long indirectOffset,
        GlBuffer countBuffer,
        long drawCountOffset,
        int maxDrawCount,
        int stride
    ) {
        if (maxDrawCount <= 0 || stride < DRAW_INDIRECT_COMMAND_STRIDE || (stride & 3) != 0) {
            throw new IllegalArgumentException(
                "Invalid indirect multi-draw parameters: maxDrawCount=" + maxDrawCount + ", stride=" + stride
            );
        }
        if (indirectOffset < 0L || (indirectOffset & 3L) != 0L) {
            throw new IllegalArgumentException("Invalid indirectOffset: " + indirectOffset);
        }
        if (drawCountOffset < 0L || (drawCountOffset & 3L) != 0L) {
            throw new IllegalArgumentException("Invalid drawCountOffset: " + drawCountOffset);
        }
        long cmdSpanBytes = (long) maxDrawCount * stride;
        long cmdCap = cmdBuffer.sizeBytes();
        if (indirectOffset > cmdCap || cmdSpanBytes > cmdCap - indirectOffset) {
            throw new IndexOutOfBoundsException(
                "Indirect draw command span [" + indirectOffset + ", " + (indirectOffset + cmdSpanBytes)
                    + ") exceeds buffer capacity " + cmdCap
            );
        }
        long cntCap = countBuffer.sizeBytes();
        if (drawCountOffset > cntCap || 4L > cntCap - drawCountOffset) {
            throw new IndexOutOfBoundsException(
                "Indirect draw count offset [" + drawCountOffset + ", " + (drawCountOffset + 4L)
                    + ") exceeds buffer capacity " + cntCap
            );
        }
    }

    private static void validateIndirectDispatch(GlBuffer cmdBuffer, long indirectOffset) {
        if (indirectOffset < 0L || (indirectOffset & 3L) != 0L) {
            throw new IllegalArgumentException("Invalid indirect dispatch offset: " + indirectOffset);
        }
        long cmdCap = cmdBuffer.sizeBytes();
        if (indirectOffset > cmdCap || DISPATCH_INDIRECT_COMMAND_BYTES > cmdCap - indirectOffset) {
            throw new IndexOutOfBoundsException(
                "Indirect dispatch command [" + indirectOffset + ", " + (indirectOffset + DISPATCH_INDIRECT_COMMAND_BYTES)
                    + ") exceeds buffer capacity " + cmdCap
            );
        }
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
            deleteProgramIfValid(spdHiZProgram);
            deleteProgramIfValid(pass2aCullProgram);
            deleteProgramIfValid(pass2bCullProgram);
            deleteProgramIfValid(prepareCompactProgram);
            deleteProgramIfValid(compactPrimsProgram);
            deleteProgramIfValid(finalizeIndirectProgram);
            deleteProgramIfValid(vbufferOpaqueProgram);
            deleteProgramIfValid(vbufferCutoutProgram);
            deleteProgramIfValid(tileClassifyProgram);
            deleteProgramIfValid(motionVrsProgram);
            deleteProgramIfValid(shadowMapProgram);
            deleteProgramIfValid(hybridShadowProgram);
            deleteProgramIfValid(clusteredLightCullProgram);
            deleteProgramIfValid(clusteredLightApplyProgram);
            deleteProgramIfValid(waterSsrProgram);
            deleteProgramIfValid(oitTranslucentProgram);
            deleteProgramIfValid(oitResolveProgram);
            deleteProgramIfValid(additiveSpecialProgram);
            deleteProgramIfValid(layer2CullProgram);
            deleteProgramIfValid(layer2EntityProgram);
            deleteProgramIfValid(layer3DynamicProgram);
            deleteProgramIfValid(particleUpdateProgram);
            deleteProgramIfValid(particleRenderProgram);
            deleteProgramIfValid(msdfTextProgram);
            deleteProgramIfValid(guiBlitProgram);
            deleteProgramIfValid(skyLutProgram);
            skyLutProgram = 0;
            deleteProgramIfValid(volumetricCloudsProgram);
            volumetricCloudsProgram = 0;
            deleteProgramIfValid(voxelClipmapRaymarchProgram);
            deleteProgramIfValid(taauResolveProgram);
            deleteProgramIfValid(bloomTonemapProgram);
            deleteProgramIfValid(lumenShadowAoProgram);
            deleteProgramIfValid(lumenVoxelGiProgram);
            deleteProgramIfValid(lumenGiDenoiseProgram);
            deleteProgramIfValid(lumenFroxelInjectProgram);
            deleteProgramIfValid(lumenFroxelScatterProgram);
            deleteProgramIfValid(lumenFroxelApplyProgram);
            deleteProgramIfValid(lumenBloomDownProgram);
            deleteProgramIfValid(lumenBloomUpProgram);
            deleteProgramIfValid(lumenExposureHistProgram);
            deleteProgramIfValid(lumenExposureAdaptProgram);
            deleteProgramIfValid(resolveMvpProgram);
            resolveMvpProgram = 0;
            deleteProgramIfValid(resolveTileMultiBucketProgram);
            resolveTileMultiBucketProgram = 0;
            deleteProgramIfValid(resolveDirectFragMultiProgram);
            resolveDirectFragMultiProgram = 0;
            for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                deleteProgramIfValid(resolveSingleBucketPrograms[b]);
                resolveSingleBucketPrograms[b] = 0;
                deleteProgramIfValid(resolveDirectSingleBucketPrograms[b]);
                resolveDirectSingleBucketPrograms[b] = 0;
                deleteProgramIfValid(resolveDirectFragSingleBucketPrograms[b]);
                resolveDirectFragSingleBucketPrograms[b] = 0;
            }
            deleteProgramIfValid(compositeProgram);
            compositeProgram = 0;

            deleteTextureViews(prevHiZLevelViews);
            deleteTextureViews(currHiZLevelViews);
            prevHiZLevelViews = new int[0];
            currHiZLevelViews = new int[0];
            if (prevHiZTex != null) {
                prevHiZTex.close();
            }
            if (currHiZTex != null) {
                currHiZTex.close();
            }
            dummyHiZImageTex.close();

            resourcePool.close();
            lastMotionVecTexId = 0;
            lastOctNormalTexId = 0;
            lastVrsMaskTexId = 0;
            lastShadowAoTexId = 0;
            profiler.close();
            nearestClampSampler.close();
            linearClampSampler.close();
            linearRepeatSampler.close();
            nearestMipmapNearestClampSampler.close();
            nearestMipmapLinearClampSampler.close();
            emptyVao.close();
            stagingRing.close();
            for (int i = retiredStagingRings.size() - 1; i >= 0; i--) {
                retiredStagingRings.get(i).close();
            }
            retiredStagingRings.clear();
            workerStagingPool.close();

            frameUboBuffer.close();
            shadowUboBuffer.close();
            environmentUboBuffer.close();
            sectionTableBuffer.close();
            sparseLightPoolBuffer.close();
            voxelSolidMaskBuffer.close();
            voxelApproxMaskBuffer.close();
            lightClusterBuffer.close();
            shadowMapFbo.close();
            shadowMapTex.close();
            voxelClipmapCache.close();
            clipmapColumnBuffer.close();
            skyLutTex.close();
            atmosTransmittanceTex.close();
            atmosMultiScatterTex.close();
            lumenExposureBuffer.close();
            closeLumenTextures();
            closePhase5ResolutionTextures();
            voxelMaskManager.close();
            clusteredLightManager.close();
            translucentQuadBuffer.close();
            layer2VertexBuffer.close();
            layer2MeshletBuffer.close();
            layer2PoseBuffer.close();
            layer2KineticBuffer.close();
            layer2InstanceBuffer.close();
            layer2IndirectBuffer.close();
            layer2VisibleCounterBuffer.close();
            layer3VertexBuffer.close();
            particleBuffer.close();
            particleIndirectBuffer.close();
            particleAliveBuffer.close();
            msdfGlyphBuffer.close();
            translucentManager.close();
            layer2Manager.close();
            layer3DynamicRing.close();
            gpuParticles.close();
            msdfTextRenderer.close();
            MemoryUtil.memFree(particleReadbackScratch);
            MemoryUtil.memFree(layer2ReadbackScratch);
            sectionGridTex.close();
            axisQuadBuffer.close();
            subVoxelQuadBuffer.close();
            clusterMetaBuffer.close();
            visibleClusterBuffer.close();
            disoccludedCandidatesBuffer.close();
            workQueueBuffer.close();
            compactedPrimBuffer.close();
            materialTableBuffer.close();
            drawIndirectBuffer.close();
            indirectCountBuffer.close();
            for (int i = 0; i < COUNTER_READBACK_SLOTS; i++) {
                counterReadbackPending[i] = false;
                if (counterReadbackFences[i] != 0L) {
                    GL32C.glDeleteSync(counterReadbackFences[i]);
                    counterReadbackFences[i] = 0L;
                }
                if (counterReadbackRing[i] != null) {
                    if (counterReadbackMappedPtrs[i] != 0L) {
                        GL45C.glUnmapNamedBuffer(counterReadbackRing[i].id());
                        counterReadbackMappedPtrs[i] = 0L;
                    }
                    counterReadbackRing[i].close();
                    counterReadbackRing[i] = null;
                }
            }
            sectionVisBitsetBuffer.close();
            tileListBuffer.close();
            tileDispatchIndirectBuffer.close();

            textureArrayManager.close();
            biomeColorMap.close();
            lightPool.close();
            sectionTable.close();
            materialRegistry.close();

            MemoryUtil.nmemFree(axisQuadMirrorPtr);
            MemoryUtil.nmemFree(subVoxelQuadMirrorPtr);
            MemoryUtil.nmemFree(clusterMetaMirrorPtr);
            MemoryUtil.nmemFree(sectionVisMirrorPtr);
            MemoryUtil.nmemFree(sectionVisScratchPtr);
            MemoryUtil.memFree(clearUIntScratch);
            MemoryUtil.memFree(clearFloatScratch);
        }
    }
}
