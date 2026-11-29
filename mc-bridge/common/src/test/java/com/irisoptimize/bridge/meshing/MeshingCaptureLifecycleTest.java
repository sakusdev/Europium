package com.irisoptimize.bridge.meshing;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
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
