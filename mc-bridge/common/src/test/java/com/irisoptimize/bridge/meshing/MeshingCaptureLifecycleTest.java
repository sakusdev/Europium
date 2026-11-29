package com.irisoptimize.bridge.meshing;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.coregl.buffer.WorkerStagingPool;
import com.irisoptimize.coregl.debug.GlDebugMessenger;
import com.irisoptimize.pipeline.mvp.MvpRenderPipeline;
import com.irisoptimize.pipeline.section.SectionTableManager;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class MeshingCaptureLifecycleTest {

    @Test
    void sixtyFourTasksAcrossWorkerThreadsAndMainThreadSucceedAfterAbortAndReset() throws Exception {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(256);
        int matId = mapper.getOrRegister(0.0f, 0.0f, 0.25f, 0.25f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);

        // Main-thread localContext simulation (16 tasks) + 3 worker threads (16 tasks each) = 64 tasks
        try (MeshingCaptureContext mainCtx = new MeshingCaptureContext(mapper)) {
            for (int t = 0; t < 16; t++) {
                try (SectionMeshPayload payload = runSingleSectionTask(mainCtx, t, 4, -t, matId)) {
                    assertNotNull(payload);
                    assertFalse(payload.isEmpty());
                    assertEquals(1, payload.axisOpaqueCount());
                    assertEquals(t, payload.secX());
                    assertEquals(-t, payload.secZ());
                }
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<Callable<Integer>> workers = new ArrayList<>();
            for (int w = 0; w < 3; w++) {
                final int workerId = w;
                workers.add(() -> {
                    int completed = 0;
                    try (MeshingCaptureContext workerCtx = new MeshingCaptureContext(mapper)) {
                        for (int i = 0; i < 16; i++) {
                            int sx = 100 + workerId * 16 + i;
                            int sz = -(workerId * 16 + i);
                            try (SectionMeshPayload payload = runSingleSectionTask(workerCtx, sx, 3, sz, matId)) {
                                assertNotNull(payload);
                                assertFalse(payload.isEmpty());
                                assertEquals(1, payload.axisOpaqueCount());
                                assertEquals(sx, payload.secX());
                                assertEquals(sz, payload.secZ());
                                completed++;
                            }
                        }
                    }
                    return completed;
                });
            }
            int totalWorkerTasks = 0;
            for (Future<Integer> f : pool.invokeAll(workers)) {
                totalWorkerTasks += f.get();
            }
            assertEquals(48, totalWorkerTasks);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void emptyRebuildProducesNonNullEmptyPayloadWithExactCoordinatesAndSupportsReleaseNativeBuffersReuse() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
        int matId = mapper.getOrRegister(0.0f, 0.0f, 0.5f, 0.5f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);

        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)) {
            ctx.beginSection(-21, -4, -3);
            try (SectionMeshPayload empty = ctx.buildPayloadAndReset()) {
                assertNotNull(empty, "Empty rebuild must still carry section coordinates");
                assertTrue(empty.isEmpty());
                assertEquals(0, empty.totalQuadCount());
                assertEquals(-21, empty.secX());
                assertEquals(-4, empty.secY());
                assertEquals(-3, empty.secZ());
            }
            ctx.abortAndReset();

            // Simulate worker thread exit / ChunkBuilder.shutdown() releasing native scratch buffers
            ctx.releaseNativeBuffers();

            // Subsequent reuse must reallocate native buffers cleanly
            try (SectionMeshPayload rebuilt = runSingleSectionTask(ctx, 5, 2, -7, matId)) {
                assertNotNull(rebuilt);
                assertFalse(rebuilt.isEmpty());
                assertEquals(1, rebuilt.axisOpaqueCount());
                assertEquals(5, rebuilt.secX());
                assertEquals(2, rebuilt.secY());
                assertEquals(-7, rebuilt.secZ());
            }
        }
    }

    @Test
    void applySectionPayloadRemovesPriorGeometryOnBothEmptyPayloadAndNullPayload() throws Exception {
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();
        boolean glfwInit = GLFW.glfwInit();
        Assumptions.assumeTrue(glfwInit, "GLFW failed to initialize in this environment");

        long window = 0L;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);

            window = GLFW.glfwCreateWindow(64, 64, "iris-bridge-payload-lifecycle-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
            int matId = mapper.getOrRegister(0.0f, 0.0f, 0.5f, 0.5f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
            IrisOptimizeWorldRenderer renderer = IrisOptimizeWorldRenderer.getInstance();

            try (
                MvpRenderPipeline pipeline = new MvpRenderPipeline(64, 64);
                MeshingCaptureContext ctx = new MeshingCaptureContext(mapper)
            ) {
                pipeline.materialRegistry().registerAtlasSprite("test:stone", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f);

                // 1. Upload initial non-empty section
                try (SectionMeshPayload full = runSingleSectionTask(ctx, -3, 4, -5, matId)) {
                    renderer.applySectionPayload(pipeline, -3, 4, -5, full);
                }
                int secId = pipeline.sectionTable().getSectionId(-3, 4, -5);
                assertNotEquals(SectionTableManager.UNLOADED_SECTION_ID, secId);
                assertEquals(1, pipeline.allocatedAxisQuadCount());
                assertEquals(1, pipeline.allocatedClusterCount());

                // 2. Empty payload removes prior geometry
                ctx.beginSection(-3, 4, -5);
                try (SectionMeshPayload empty = ctx.buildPayloadAndReset()) {
                    assertNotNull(empty);
                    assertTrue(empty.isEmpty());
                    renderer.applySectionPayload(pipeline, -3, 4, -5, empty);
                }
                assertEquals(0, pipeline.allocatedAxisQuadCount());
                assertEquals(0, pipeline.allocatedClusterCount());

                // 3. Re-upload non-empty, then pass null payload (BuiltSectionInfo.EMPTY synthetic output)
                try (SectionMeshPayload full2 = runSingleSectionTask(ctx, -3, 4, -5, matId)) {
                    renderer.applySectionPayload(pipeline, -3, 4, -5, full2);
                }
                assertEquals(1, pipeline.allocatedAxisQuadCount());
                assertEquals(1, pipeline.allocatedClusterCount());

                renderer.applySectionPayload(pipeline, -3, 4, -5, null);
                assertEquals(0, pipeline.allocatedAxisQuadCount());
                assertEquals(0, pipeline.allocatedClusterCount());
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }

    @Test
    void workerStagingStagesDirectSlicesAndFallsBackCleanlyOnExhaustionAndReload() throws Exception {
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();
        boolean glfwInit = GLFW.glfwInit();
        Assumptions.assumeTrue(glfwInit, "GLFW failed to initialize in this environment");

        long window = 0L;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE);

            window = GLFW.glfwCreateWindow(64, 64, "iris-bridge-worker-staging-fallback-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
                int matId = mapper.getOrRegister(0.0f, 0.0f, 0.5f, 0.5f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
                IrisOptimizeWorldRenderer renderer = IrisOptimizeWorldRenderer.getInstance();

                // Tiny 256B worker staging slot to deterministically exercise exhaustion fallback
                MvpRenderPipeline.Config tinyCfg = new MvpRenderPipeline.Config(
                    64, 64, 256, 256, 64, 4096L, null, false, 256L
                );

                SectionMeshPayload staleFromPipeline1;
                try (MvpRenderPipeline pipeline1 = new MvpRenderPipeline(64, 64, tinyCfg)) {
                    renderer.installSectionEvictionHook(pipeline1);
                    int preRegSec1 = pipeline1.sectionTable().loadSection(2, 4, -3, 0);
                    int preRegSec2 = pipeline1.sectionTable().loadSection(3, 4, -3, 0);
                    try (MeshingCaptureContext ctx = new MeshingCaptureContext(
                        mapper,
                        pipeline1::workerStagingPool,
                        (sx, sy, sz) -> pipeline1.sectionTable().getSectionId(sx, sy, sz)
                    )) {
                        // 1. Direct staging succeeds -> StagedSlice is attached AND hostPtr fallback is retained
                        SectionMeshPayload staged = runSingleSectionTask(ctx, 2, 4, -3, matId);
                        try {
                            assertTrue(staged.hasAnyStagedSlice());
                            assertNotNull(staged.axisOpaqueStaged());
                            assertNotEquals(0L, staged.axisOpaquePtr());
                            assertEquals(preRegSec1, staged.axisOpaqueStaged().sectionId());
                            assertEquals(pipeline1.stagingEpoch(), staged.axisOpaqueStaged().epoch());

                            renderer.applySectionPayload(pipeline1, 2, 4, -3, staged);
                            assertEquals(1, pipeline1.allocatedAxisQuadCount());
                            assertEquals(preRegSec1, renderer.getPreRegisteredSectionId(2, 4, -3));
                        } finally {
                            staged.close();
                        }

                        // Ring-grid wrap collision (2 + 128 = 130) must evict (2,4,-3) from preRegisteredSectionIds and reclaim geometry
                        try (MeshingCaptureContext hostCtx = new MeshingCaptureContext(mapper, () -> null, (sx, sy, sz) -> 0);
                             SectionMeshPayload wrappedPayload = runSingleSectionTask(hostCtx, 130, 4, -3, matId)) {
                            renderer.applySectionPayload(pipeline1, 130, 4, -3, wrappedPayload);
                        }
                        assertEquals(SectionTableManager.UNLOADED_SECTION_ID, renderer.getPreRegisteredSectionId(2, 4, -3));
                        assertNotEquals(SectionTableManager.UNLOADED_SECTION_ID, renderer.getPreRegisteredSectionId(130, 4, -3));
                        assertEquals(1, pipeline1.allocatedAxisQuadCount());
                        // Re-register (2, 4, -3) so the remaining test checks work cleanly
                        preRegSec1 = pipeline1.sectionTable().loadSection(2, 4, -3, 0);
                        try (MeshingCaptureContext hostCtx = new MeshingCaptureContext(mapper, () -> null, (sx, sy, sz) -> 0);
                             SectionMeshPayload restorePayload = runSingleSectionTask(hostCtx, 2, 4, -3, matId)) {
                            renderer.applySectionPayload(pipeline1, 2, 4, -3, restorePayload);
                        }
                        preRegSec1 = pipeline1.sectionTable().getSectionId(2, 4, -3);

                        // 2. Exhaust remaining slot bytes so next worker task overflows -> transparent host fallback
                        WorkerStagingPool.Slice filler = new WorkerStagingPool.Slice();
                        assertTrue(pipeline1.workerStagingPool().tryClaimSlice(240, 4, filler));
                        pipeline1.workerStagingPool().finishWrite(filler);

                        try (SectionMeshPayload fallbackPayload = runSingleSectionTask(ctx, 3, 4, -3, matId)) {
                            assertFalse(fallbackPayload.hasAnyStagedSlice());
                            assertNotEquals(0L, fallbackPayload.axisOpaquePtr());
                            renderer.applySectionPayload(pipeline1, 3, 4, -3, fallbackPayload);
                            assertEquals(2, pipeline1.allocatedAxisQuadCount());
                        }

                        // 3. Stage a payload under pipeline1's epoch, then reload to pipeline2
                        pipeline1.workerStagingPool().rotateAndFlushActiveSlot();
                        staleFromPipeline1 = runSingleSectionTask(ctx, 2, 4, -3, matId);
                        assertTrue(staleFromPipeline1.hasAnyStagedSlice());
                        assertEquals(preRegSec1, staleFromPipeline1.axisOpaqueStaged().sectionId());
                    }
                }

                // pipeline1 is now closed; pipeline2 has a new stagingEpoch
                try (MvpRenderPipeline pipeline2 = new MvpRenderPipeline(64, 64, tinyCfg)) {
                    pipeline2.sectionTable().loadSection(2, 4, -3, 0);
                    try (staleFromPipeline1) {
                        assertNotEquals(pipeline2.stagingEpoch(), staleFromPipeline1.axisOpaqueStaged().epoch());
                        // Must safely ignore stale staged slice without touching closed pipeline1 staging pool,
                        // falling back cleanly to hostPtr with zero dropped quads.
                        renderer.applySectionPayload(pipeline2, 2, 4, -3, staleFromPipeline1);
                        assertEquals(1, pipeline2.allocatedAxisQuadCount());
                    }
                }

                assertEquals(0, debugMessenger.highOrMediumCount());
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }

    @Test
    void expiredStagedSliceSlotCycleFallsBackCleanlyToHostPtrWithZeroDroppedQuads() throws Exception {
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();
        boolean glfwInit = GLFW.glfwInit();
        Assumptions.assumeTrue(glfwInit, "GLFW failed to initialize in this environment");

        long window = 0L;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE);

            window = GLFW.glfwCreateWindow(64, 64, "iris-bridge-slot-cycle-fallback-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
                int matId = mapper.getOrRegister(0.0f, 0.0f, 0.5f, 0.5f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);
                IrisOptimizeWorldRenderer renderer = IrisOptimizeWorldRenderer.getInstance();
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 256, 256, 64, 4096L, null, false, 4096L
                );

                try (MvpRenderPipeline pipeline = new MvpRenderPipeline(64, 64, cfg)) {
                    int secId = pipeline.sectionTable().loadSection(4, 4, -2, 0);
                    try (MeshingCaptureContext ctx = new MeshingCaptureContext(
                        mapper,
                        pipeline::workerStagingPool,
                        (sx, sy, sz) -> pipeline.sectionTable().getSectionId(sx, sy, sz)
                    ); SectionMeshPayload payload = runSingleSectionTask(ctx, 4, 4, -2, matId)) {
                        SectionMeshPayload.StagedSlice staged = payload.axisOpaqueStaged();
                        assertNotNull(staged);
                        assertTrue(staged.isValid());
                        assertNotEquals(0L, payload.axisOpaquePtr());
                        assertTrue(pipeline.workerStagingPool().isSlotCycleValid(staged.slot(), staged.slotCycle()));

                        // Rotate WorkerStagingPool >= 3 frames so the staged slot wraps and its slotCycle expires
                        for (int i = 0; i < 3; i++) {
                            pipeline.workerStagingPool().rotateAndFlushActiveSlot();
                        }
                        while (pipeline.workerStagingPool().pollCompletion() != null) {
                            // Drain completion queue
                        }

                        assertFalse(pipeline.workerStagingPool().isSlotCycleValid(staged.slot(), staged.slotCycle()));
                        renderer.applySectionPayload(pipeline, 4, 4, -2, payload);
                        assertEquals(1, pipeline.allocatedAxisQuadCount());
                        assertEquals(1, pipeline.allocatedClusterCount());
                        assertEquals(secId, pipeline.sectionTable().getSectionId(4, 4, -2));
                    }
                }

                assertEquals(0, debugMessenger.highOrMediumCount());
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }

    @Test
    void unregisteredSectionAndSlotRingMathExhaustionFallBackSafelyWithoutGl() {
        SpriteMaterialMapper mapper = new SpriteMaterialMapper(64);
        int matId = mapper.getOrRegister(0.0f, 0.0f, 0.5f, 0.5f, 0.0f, SpriteMaterialMapper.DEFAULT_TINT_WHITE);

        // When workerStagingSupplier returns null or section ID == 0 (unregistered), host copy fallback applies
        try (MeshingCaptureContext ctx = new MeshingCaptureContext(mapper, () -> null, (sx, sy, sz) -> 0)) {
            try (SectionMeshPayload payload = runSingleSectionTask(ctx, -100, 4, 250, matId)) {
                assertFalse(payload.hasAnyStagedSlice());
                assertNotEquals(0L, payload.axisOpaquePtr());
                assertEquals(1, payload.axisOpaqueCount());
            }
        }

        // Verify SlotRingMath exhaustion & close drain safety on pure CPU
        WorkerStagingPool.SlotRingMath ring = new WorkerStagingPool.SlotRingMath(64L, 3);
        WorkerStagingPool.Slice s1 = new WorkerStagingPool.Slice();
        assertTrue(ring.tryClaimSlice(48, 4, s1));
        assertFalse(ring.tryClaimSlice(32, 4, new WorkerStagingPool.Slice()));
        ring.finishWrite(s1);
        ring.beginCloseAndDrainWriters();
        assertFalse(ring.tryClaimSlice(16, 4, new WorkerStagingPool.Slice()));
        assertEquals(0, ring.inFlightWriterCount(0));

        // Verify IrisOptimizeWorldRenderer section key packing handles negative/large coords losslessly
        long k1 = IrisOptimizeWorldRenderer.packSectionKey(-62500, -4, 62500);
        long k2 = IrisOptimizeWorldRenderer.packSectionKey(-62500, 4, 62500);
        long k3 = IrisOptimizeWorldRenderer.packSectionKey(62500, -4, -62500);
        assertNotEquals(k1, k2);
        assertNotEquals(k1, k3);
        assertEquals(SectionTableManager.UNLOADED_SECTION_ID,
            IrisOptimizeWorldRenderer.getInstance().getPreRegisteredSectionId(999_999, 12, -999_999));
    }

    private static SectionMeshPayload runSingleSectionTask(
        MeshingCaptureContext ctx,
        int secX,
        int secY,
        int secZ,
        int matId
    ) {
        ctx.beginSection(secX, secY, secZ);
        SectionQuadClassifier.classifyAndEmit(
            2.0f, 4.0f, 8.0f, 0.0f, 0.0f,
            3.0f, 4.0f, 8.0f, 1.0f, 0.0f,
            3.0f, 5.0f, 8.0f, 1.0f, 1.0f,
            2.0f, 5.0f, 8.0f, 0.0f, 1.0f,
            matId,
            0,
            0,
            false,
            false,
            false,
            false,
            ctx
        );
        SectionMeshPayload payload = ctx.buildPayloadAndReset();
        ctx.abortAndReset(); // Simulates ChunkBuildContext.cleanup()
        return payload;
    }
}
