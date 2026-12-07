package org.sakus.europium.pipeline.mvp;

import org.sakus.europium.coregl.GlCapabilityLimits;
import org.sakus.europium.coregl.buffer.WorkerStagingPool;
import org.sakus.europium.coregl.debug.GlDebugMessenger;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.dsa.GlFramebuffer;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.sakus.europium.coregl.dsa.GlVertexArray;
import org.sakus.europium.coregl.layout.MaterialEntryLayout;
import org.sakus.europium.coregl.layout.PackedAxisQuadLayout;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.coregl.layout.SubVoxelQuadLayout;
import org.sakus.europium.coregl.layout.TranslucentQuadLayout;
import org.sakus.europium.coregl.layout.VoxelSectionMaskLayout;
import org.sakus.europium.coregl.math.ReversedZMath;
import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.sakus.europium.coregl.shader.ProgramBinaryCache;
import org.sakus.europium.coregl.state.GlPixelUnpackState;
import org.sakus.europium.pipeline.VBufferWord;
import org.sakus.europium.pipeline.cull.GpuCompactionReference;
import org.sakus.europium.pipeline.layer2.Layer2InstanceManager;
import org.sakus.europium.pipeline.light.SparseLightPoolManager;
import org.sakus.europium.pipeline.material.MaterialAtlasRegistry;
import org.sakus.europium.pipeline.particles.GpuParticleSystem;
import org.sakus.europium.pipeline.section.CameraRelativeFrameState;
import org.sakus.europium.pipeline.section.SectionTableManager;
import org.sakus.europium.pipeline.shaderpack.LoadedShaderPack;
import org.sakus.europium.pipeline.shaderpack.ShaderPackLoader;
import org.sakus.europium.pipeline.texture.TextureArrayBucketManager;
import org.sakus.europium.pipeline.translucent.TranslucentPassManager;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live headless GLFW OpenGL 4.6 Core end-to-end verification of {@link MvpRenderPipeline}.
 */
class MvpPipelineHeadlessTest {
    private static final int WIDTH = 128;
    private static final int HEIGHT = 128;
    private static final int ATLAS_SIZE = 64;

    private static final float SKY_R = 0.25f;
    private static final float SKY_G = 0.50f;
    private static final float SKY_B = 0.90f;

    @Test
    void rendersOpaqueAxisAndSubVoxelCutoutWithReversedZDepthWritebackAndRestoresVanillaState() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-headless-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                GlCapabilityLimits.ValidationResult limits = GlCapabilityLimits.queryFromCurrentContext().validate();
                assertTrue(limits.passed(), "GL 4.6 limits failed: " + limits.failureReasons());

                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    GlVertexArray sentinelVao = new GlVertexArray();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    vanillaColorTex.allocateImmutable(1, GL11C.GL_RGBA8, WIDTH, HEIGHT);
                    vanillaColorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaColorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    vanillaDepthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, WIDTH, HEIGHT);
                    vanillaDepthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaDepthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    vanillaFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, vanillaColorTex, 0);
                    vanillaFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, vanillaDepthTex, 0);
                    vanillaFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    vanillaFbo.assertComplete();

                    // Register materials in MaterialTableBuffer (48B), keeping geometry structs 100% pure:
                    // Quadrant (0,0)-(0.5,0.5): opaque red
                    // Quadrant (0.5,0)-(1.0,0.5): opaque green
                    // Quadrant (0,0.5)-(0.5,1.0): cutout (alpha=0 outer border, alpha=1 cyan center)
                    int matAxisRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matSubGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matSubCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:cutout_cyan", 0.0f, 0.5f, 0.5f, 0.5f, 0.5f
                    );

                    // Load static section at large coordinates (origin X = 1,000,000) for C5 verification
                    int secId = pipeline.sectionTable().loadSection(
                        62_500,
                        4,
                        -100,
                        SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    // Upload Layer 1a PackedAxisQuad (+Z face at z=4+1=5, x in [1, 4], y in [3, 6])
                    long axisPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long subOpaquePtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                    long subCutoutPtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(
                            axisPtr,
                            1, 3, 4,
                            3, 3,
                            3, // +Z face -> normal (0, 0, +1), face plane z = 5
                            false,
                            0,
                            matAxisRed,
                            0,
                            secId,
                            0
                        );
                        pipeline.uploadAxisQuads(secId, axisPtr, 1, false);

                        // Upload Layer 1b opaque SubVoxelQuad at x in [6, 9], y in [3, 6], z = 5
                        SubVoxelQuadLayout.write(
                            subOpaquePtr,
                            6.0f, 3.0f, 5.0f,
                            3.0f, 0.0f, 0.0f,
                            0.0f, 3.0f, 0.0f,
                            matSubGreen,
                            0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                            0,
                            secId,
                            0
                        );
                        pipeline.uploadSubVoxelQuads(secId, subOpaquePtr, 1, false);

                        // Upload Layer 1b cutout SubVoxelQuad at x in [11, 15], y in [3, 7], z = 5
                        SubVoxelQuadLayout.write(
                            subCutoutPtr,
                            11.0f, 3.0f, 5.0f,
                            4.0f, 0.0f, 0.0f,
                            0.0f, 4.0f, 0.0f,
                            matSubCutout,
                            0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                            0,
                            secId,
                            SubVoxelQuadLayout.FLAG_CUTOUT
                        );
                        pipeline.uploadSubVoxelQuads(secId, subCutoutPtr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(axisPtr);
                        MemoryUtil.nmemFree(subOpaquePtr);
                        MemoryUtil.nmemFree(subCutoutPtr);
                    }

                    // Establish baseline vanilla OpenGL state before invoking renderFrame
                    GL45C.glClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
                    GL11C.glDepthFunc(GL11C.GL_LEQUAL);
                    GL11C.glViewport(0, 0, WIDTH, HEIGHT);
                    GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, vanillaFbo.id());
                    GL30C.glBindVertexArray(sentinelVao.id());
                    GL20C.glUseProgram(0);

                    // Camera placed at world (1_000_008.0, 68.5, -1585.0) looking toward -Z at section z = -1595
                    double camX = 1_000_008.0;
                    double camY = 68.5;
                    double camZ = -1585.0;

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                    for (int frame = 0; frame < 3; frame++) {
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);

                        // Slightly move camera on subsequent frames; static sections must NOT become dirty
                        double curCamX = camX + frame * 0.001;
                        pipeline.frameState().updateLookAtPerspective(
                            curCamX, camY, camZ,
                            camX, camY, camZ,
                            0.0f, 0.0f, -1.0f,
                            0.0f, 1.0f, 0.0f,
                            (float) Math.toRadians(70.0),
                            (float) WIDTH / (float) HEIGHT,
                            0.05f,
                            512.0f
                        );
                        // Sun direction = (0, 0, +1) -> N=(0,0,1) yields shade = 1.0 * 0.6 + 0.4 = 1.0
                        pipeline.frameState().setLightingAndTiming(
                            0.0f, 0.0f, 1.0f, 1.0f,
                            0.0f, 0.0f,
                            WIDTH, HEIGHT,
                            10 + frame, 0.5f, 1.0f, frame
                        );

                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());

                        // Static section table must remain completely clean after frame 0
                        assertEquals(0, pipeline.sectionTable().dirtyCount());

                        // Verify VanillaGlStateGuard restored exact baseline GL state
                        assertEquals(GL45C.GL_LOWER_LEFT, GL11C.glGetInteger(GL45C.GL_CLIP_ORIGIN));
                        assertEquals(GL45C.GL_NEGATIVE_ONE_TO_ONE, GL11C.glGetInteger(GL45C.GL_CLIP_DEPTH_MODE));
                        assertEquals(GL11C.GL_LEQUAL, GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC));
                        assertEquals(vanillaFbo.id(), GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING));
                        assertEquals(vanillaFbo.id(), GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING));
                        assertEquals(sentinelVao.id(), GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING));
                        assertEquals(0, GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM));
                        int[] vp = new int[4];
                        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, vp);
                        assertArrayEquals(new int[]{0, 0, WIDTH, HEIGHT}, vp);
                    }
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }

                    // Verify TransientResourcePool created zero extra GL resources after warmup
                    assertEquals(3, pipeline.resourcePool().createdTextureCount());
                    assertEquals(1, pipeline.resourcePool().createdFramebufferCount());
                    assertTrue(pipeline.resourcePool().reuseHitCount() >= 6);

                    GL11C.glFinish();
                    pipeline.profiler().pollAvailableResults();
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_2A_CULL));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_2A_COMPACT));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_3A_OPAQUE));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_2B_HIZ));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_2B_CULL));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_2B_COMPACT));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_3B_CUTOUT));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_END_HIZ));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_6A_RESOLVE));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_9_COMPOSITE));

                    // Read back mock vanilla FBO RGBA8 color and D32F depth
                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    try {
                        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback);
                        GL45C.glGetTextureImage(
                            vanillaDepthTex.id(),
                            0,
                            GL11C.GL_DEPTH_COMPONENT,
                            GL11C.GL_FLOAT,
                            depthReadback
                        );

                        // Project known 3D centers of the 3 quads to pixel coordinates
                        int[] axisPx = projectWorldPointToPixel(
                            pipeline,
                            1_000_002.5, 68.5, -1595.0
                        );
                        int[] subOpaquePx = projectWorldPointToPixel(
                            pipeline,
                            1_000_007.5, 68.5, -1595.0
                        );
                        int[] cutoutCenterPx = projectWorldPointToPixel(
                            pipeline,
                            1_000_013.0, 69.0, -1595.0
                        );
                        // Cutout border at corner of cutout quad (s ~ 0.08, t ~ 0.08 -> alpha = 0 texel)
                        int[] cutoutBorderPx = projectWorldPointToPixel(
                            pipeline,
                            1_000_011.2, 67.2, -1595.0
                        );

                        // 1. Sky pixel (top-left corner) preserves vanilla sky color and depth == 1.0
                        assertSkyPixel(colorReadback, depthReadback, 4, HEIGHT - 4);

                        // 2. Layer 1a PackedAxisQuad renders opaque red (220 * 0.8 = 176) and writes valid vanilla depth
                        int axisIdx = (axisPx[1] * WIDTH + axisPx[0]) * 4;
                        int axisR = colorReadback.get(axisIdx) & 0xFF;
                        int axisG = colorReadback.get(axisIdx + 1) & 0xFF;
                        int axisB = colorReadback.get(axisIdx + 2) & 0xFF;
                        float axisDepth = depthReadback.get(axisPx[1] * WIDTH + axisPx[0]);
                        assertTrue(axisR >= 160 && axisG < 70 && axisB < 70,
                            "Expected red axis quad pixel, got RGB=(" + axisR + "," + axisG + "," + axisB + ")");
                        assertTrue(axisDepth > 0.0f && axisDepth < 1.0f, "Expected terrain depth in (0,1), got " + axisDepth);

                        // 3. Layer 1b opaque SubVoxelQuad renders opaque green (220 * 0.8 = 176) and writes valid vanilla depth
                        int subIdx = (subOpaquePx[1] * WIDTH + subOpaquePx[0]) * 4;
                        int subR = colorReadback.get(subIdx) & 0xFF;
                        int subG = colorReadback.get(subIdx + 1) & 0xFF;
                        int subB = colorReadback.get(subIdx + 2) & 0xFF;
                        float subDepth = depthReadback.get(subOpaquePx[1] * WIDTH + subOpaquePx[0]);
                        assertTrue(subG >= 160 && subR < 70 && subB < 70,
                            "Expected green SubVoxel quad pixel, got RGB=(" + subR + "," + subG + "," + subB + ")");
                        assertTrue(subDepth > 0.0f && subDepth < 1.0f, "Expected terrain depth in (0,1), got " + subDepth);

                        // 4. Cutout alpha=0 border texel MUST be discarded -> sky blue & depth == 1.0 preserved
                        assertSkyPixel(colorReadback, depthReadback, cutoutBorderPx[0], cutoutBorderPx[1]);

                        // 5. Cutout alpha=1 center texel MUST render cyan (G=200*0.8=160, B=240*0.8=192) and write valid vanilla depth
                        int cutIdx = (cutoutCenterPx[1] * WIDTH + cutoutCenterPx[0]) * 4;
                        int cutR = colorReadback.get(cutIdx) & 0xFF;
                        int cutG = colorReadback.get(cutIdx + 1) & 0xFF;
                        int cutB = colorReadback.get(cutIdx + 2) & 0xFF;
                        float cutDepth = depthReadback.get(cutoutCenterPx[1] * WIDTH + cutoutCenterPx[0]);
                        assertTrue(cutB >= 170 && cutG >= 145 && cutR < 70,
                            "Expected cyan cutout center pixel, got RGB=(" + cutR + "," + cutG + "," + cutB + ")");
                        assertTrue(cutDepth > 0.0f && cutDepth < 1.0f, "Expected cutout depth in (0,1), got " + cutDepth);

                        // Verify vanilla depth matches clamp(1.0 - revZ, 0.0, 1.0) analytically for z = -1595 (camDist = 10.0)
                        float expectedRevZ = projectCamRelReversedZ(pipeline, 0.0f, 0.0f, -10.0f);
                        float expectedVanillaDepth = Math.max(0.0f, Math.min(1.0f, 1.0f - expectedRevZ));
                        assertEquals(expectedVanillaDepth, axisDepth, 1e-3f);
                        assertEquals(expectedVanillaDepth, subDepth, 1e-3f);
                        assertEquals(expectedVanillaDepth, cutDepth, 1e-3f);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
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
    void depthWritebackMatchesVanillaForBothFiniteAndInfiniteFarProjections() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-depth-writeback-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    vanillaColorTex.allocateImmutable(1, GL11C.GL_RGBA8, WIDTH, HEIGHT);
                    vanillaColorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaColorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    vanillaDepthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, WIDTH, HEIGHT);
                    vanillaDepthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaDepthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    vanillaFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, vanillaColorTex, 0);
                    vanillaFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, vanillaDepthTex, 0);
                    vanillaFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    vanillaFbo.assertComplete();

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0,
                        4,
                        0,
                        SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    // Large 16x16 opaque quad (+Z face at z=4+1=5 -> world z=5.0)
                    long axisPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(
                            axisPtr,
                            0, 0, 4,
                            16, 16,
                            3,
                            false,
                            0,
                            matRed,
                            0,
                            secId,
                            0
                        );
                        pipeline.uploadAxisQuads(secId, axisPtr, 1, false);
                    } finally {
                        MemoryUtil.nmemFree(axisPtr);
                    }

                    GL45C.glClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
                    GL11C.glDepthFunc(GL11C.GL_LEQUAL);
                    GL11C.glViewport(0, 0, WIDTH, HEIGHT);

                    float[] view = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(
                        0.0f, 0.0f, -1.0f,
                        0.0f, 1.0f, 0.0f,
                        view
                    );
                    float zNear = 0.05f;
                    float zFar = 768.0f;
                    float fov = (float) Math.toRadians(70.0);
                    float aspect = (float) WIDTH / (float) HEIGHT;

                    float[] finiteVanillaProj = new float[16];
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(fov, aspect, zNear, zFar, finiteVanillaProj);

                    float[] infVanillaProj = new float[16];
                    float f = 1.0f / (float) Math.tan(fov * 0.5);
                    infVanillaProj[0] = f / aspect;
                    infVanillaProj[5] = f;
                    infVanillaProj[10] = -1.0f;
                    infVanillaProj[11] = -1.0f;
                    infVanillaProj[14] = -2.0f * zNear;

                    float[] zeroFovProj = new float[16];
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(0.0f, aspect, zNear, zFar, zeroFovProj);

                    double camX = 8.0;
                    double camY = 72.0;
                    double camZ = 25.0; // distance to quad plane (z=5.0) is 20.0

                    // Confirm pre-tick fov=0 projection is rejected cleanly on live pipeline frameState
                    assertFalse(pipeline.frameState().tryUpdateFromMatrices(
                        camX, camY, camZ,
                        camX, camY, camZ,
                        view, view, zeroFovProj
                    ));

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        float[][] projections = {finiteVanillaProj, infVanillaProj};
                        for (int p = 0; p < projections.length; p++) {
                            float[] proj = projections[p];
                            clearColorBuf.position(0).limit(4);
                            clearDepthBuf.position(0).limit(1);
                            GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                            GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);

                            assertTrue(pipeline.frameState().tryUpdateFromMatrices(
                                camX, camY, camZ,
                                camX, camY, camZ,
                                view, view, proj
                            ));
                            pipeline.frameState().setLightingAndTiming(
                                0.0f, 0.0f, 1.0f, 1.0f,
                                0.0f, 0.0f,
                                WIDTH, HEIGHT,
                                1 + p, 0.0f, 1.0f, p
                            );

                            pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                            GL11C.glFinish();

                            depthReadback.clear();
                            GL45C.glGetTextureImage(
                                vanillaDepthTex.id(),
                                0,
                                GL11C.GL_DEPTH_COMPONENT,
                                GL11C.GL_FLOAT,
                                depthReadback
                            );

                            int centerPixelX = WIDTH / 2;
                            int centerPixelY = HEIGHT / 2;
                            float gpuDepth = depthReadback.get(centerPixelY * WIDTH + centerPixelX);

                            // Exact vanilla NDC depth for view-space z = -20.0
                            float[] vanViewProj = new float[16];
                            ReversedZMath.multiplyMat4(proj, view, vanViewProj);
                            float clipZ = vanViewProj[10] * -20.0f + vanViewProj[14];
                            float clipW = vanViewProj[11] * -20.0f + vanViewProj[15];
                            float expectedVanillaDepth = 0.5f * (clipZ / clipW) + 0.5f;

                            assertEquals(
                                expectedVanillaDepth,
                                gpuDepth,
                                1e-5f,
                                (p == 0 ? "Finite Far" : "Infinite Far") + " GPU depth writeback mismatch"
                            );
                        }
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(depthReadback);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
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
    void sameSectionBlockBreakReclaimsSlotsUpdatesDepthAndClearsToSkyAtZeroQuads() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-block-break-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    // 2 quads overlapping center: green at z=8 (plane z=9) in front of red at z=4 (plane z=5)
                    long twoQuadsPtr = MemoryUtil.nmemAlloc(2L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(
                            twoQuadsPtr,
                            0, 0, 4, 16, 16, 3, false, 0, matRed, 0, secId, 0
                        );
                        PackedAxisQuadLayout.write(
                            twoQuadsPtr + PackedAxisQuadLayout.SIZE_BYTES,
                            0, 0, 8, 16, 16, 3, false, 0, matGreen, 0, secId, 0
                        );
                        pipeline.uploadAxisQuads(secId, twoQuadsPtr, 2, false);
                        assertEquals(2, pipeline.allocatedAxisQuadCount());
                        assertEquals(1, pipeline.allocatedClusterCount());

                        double camX = 8.0, camY = 72.0, camZ = 25.0;
                        float[] view = new float[16];
                        float[] proj = new float[16];
                        CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                        CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                            (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                        );

                        ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                        FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                        FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                        FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                        clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                        clearDepthBuf.put(0, 1.0f);
                        try {
                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            int centerPxIdx = (HEIGHT / 2) * WIDTH + (WIDTH / 2);
                            int r0 = colorReadback.get(centerPxIdx * 4) & 0xFF;
                            int g0 = colorReadback.get(centerPxIdx * 4 + 1) & 0xFF;
                            float depthFront = depthReadback.get(centerPxIdx);
                            assertTrue(g0 >= 160 && r0 < 70, "Expected front green quad initially, got G=" + g0);

                            // Break front block: remove old geometry & upload 1 red quad at z=5
                            pipeline.removeSectionGeometry(secId);
                            assertEquals(0, pipeline.allocatedAxisQuadCount());
                            assertEquals(0, pipeline.allocatedClusterCount());
                            pipeline.uploadAxisQuads(secId, twoQuadsPtr, 1, false);
                            assertEquals(1, pipeline.allocatedAxisQuadCount());
                            assertEquals(1, pipeline.allocatedClusterCount());

                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            int r1 = colorReadback.get(centerPxIdx * 4) & 0xFF;
                            int g1 = colorReadback.get(centerPxIdx * 4 + 1) & 0xFF;
                            float depthBack = depthReadback.get(centerPxIdx);
                            assertTrue(r1 >= 160 && g1 < 70, "Expected back red quad after block break, got R=" + r1);
                            assertTrue(depthBack > depthFront, "Breaking front block must increase vanilla depth");

                            // Break last block: remove section geometry -> 0 quads -> clears cleanly to sky
                            pipeline.removeSectionGeometry(secId);
                            assertEquals(0, pipeline.allocatedAxisQuadCount());
                            assertEquals(0, pipeline.allocatedClusterCount());

                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, 2, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            assertEquals(0, pipeline.opaqueAxisQuadCount());
                            assertSkyPixel(colorReadback, depthReadback, WIDTH / 2, HEIGHT / 2);
                        } finally {
                            MemoryUtil.memFree(colorReadback);
                            MemoryUtil.memFree(depthReadback);
                            MemoryUtil.memFree(clearColorBuf);
                            MemoryUtil.memFree(clearDepthBuf);
                        }
                    } finally {
                        MemoryUtil.nmemFree(twoQuadsPtr);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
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
    void rendersMultiSectionNegativeCoordinatesAroundNegativeCamera() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-negative-coords-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );

                    // Negative sections:
                    // (-21, -4, -4) -> origin (-336, -64, -64)
                    // (-20, -4, -4) -> origin (-320, -64, -64)
                    int secLeft = pipeline.sectionTable().loadSection(
                        -21, -4, -4, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    int secRight = pipeline.sectionTable().loadSection(
                        -20, -4, -4, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    assertEquals(-336, pipeline.sectionTable().originBlockX(secLeft));
                    assertEquals(-64, pipeline.sectionTable().originBlockY(secLeft));
                    assertEquals(-64, pipeline.sectionTable().originBlockZ(secLeft));
                    assertEquals(-320, pipeline.sectionTable().originBlockX(secRight));

                    long ptr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // In secLeft: x in [2, 8], y in [4, 10], z=0 (+Z face plane z=-63 -> world (-334..-328, -60..-54, -63))
                        PackedAxisQuadLayout.write(ptr, 2, 4, 0, 6, 6, 3, false, 0, matRed, 0, secLeft, 0);
                        pipeline.uploadAxisQuads(secLeft, ptr, 1, false);

                        // In secRight: x in [0, 4], y in [4, 10], z=0 (+Z face plane z=-63 -> world (-320..-316, -60..-54, -63))
                        PackedAxisQuadLayout.write(ptr, 0, 4, 0, 4, 6, 3, false, 0, matGreen, 0, secRight, 0);
                        pipeline.uploadAxisQuads(secRight, ptr, 1, false);
                    } finally {
                        MemoryUtil.nmemFree(ptr);
                    }

                    double camX = -330.5;
                    double camY = -58.0;
                    double camZ = -42.5; // looking -Z toward z = -63 (dz = 20.5)
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    pipeline.frameState().updateFromMatrices(camX, camY, camZ, camX, camY, camZ, view, view, proj);
                    pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 1.0f, 0);

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback);
                        GL45C.glGetTextureImage(vanillaDepthTex.id(), 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, depthReadback);

                        int[] redPx = projectWorldPointToPixel(pipeline, -331.0, -57.0, -63.0);
                        int[] greenPx = projectWorldPointToPixel(pipeline, -318.0, -57.0, -63.0);

                        int redIdx = (redPx[1] * WIDTH + redPx[0]) * 4;
                        assertTrue((colorReadback.get(redIdx) & 0xFF) >= 160 && (colorReadback.get(redIdx + 1) & 0xFF) < 70);
                        float redDepth = depthReadback.get(redPx[1] * WIDTH + redPx[0]);
                        assertTrue(redDepth > 0.0f && redDepth < 1.0f);

                        int greenIdx = (greenPx[1] * WIDTH + greenPx[0]) * 4;
                        assertTrue((colorReadback.get(greenIdx + 1) & 0xFF) >= 160 && (colorReadback.get(greenIdx) & 0xFF) < 70);
                        float greenDepth = depthReadback.get(greenPx[1] * WIDTH + greenPx[0]);
                        assertTrue(greenDepth > 0.0f && greenDepth < 1.0f);
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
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
    void massiveSectionLoadExpandsBuffersAndReclaimsSlotsCleanly() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-dynamic-resize-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config tinyConfig = new MvpRenderPipeline.Config(
                    8, 64, 16, 16, 4, 4096L, null, false
                );
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, tinyConfig)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    List<String> resizedBuffers = new ArrayList<>();
                    pipeline.setResizeListener((name, oldBytes, newBytes) -> {
                        assertTrue(newBytes > oldBytes);
                        resizedBuffers.add(name);
                    });

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );

                    long axisPtr = MemoryUtil.nmemAlloc(2L * PackedAxisQuadLayout.SIZE_BYTES);
                    long subPtr = MemoryUtil.nmemAlloc(2L * SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        int[] sectionIds = new int[40];
                        for (int i = 0; i < 40; i++) {
                            int secId = pipeline.sectionTable().loadSection(
                                i, 4, -i, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                            );
                            sectionIds[i] = secId;
                            for (int q = 0; q < 2; q++) {
                                PackedAxisQuadLayout.write(
                                    axisPtr + (long) q * PackedAxisQuadLayout.SIZE_BYTES,
                                    q * 2, 0, 4, 2, 2, 3, false, 0, matRed, 0, secId, 0
                                );
                                SubVoxelQuadLayout.write(
                                    subPtr + (long) q * SubVoxelQuadLayout.SIZE_BYTES,
                                    6.0f + q * 2.0f, 3.0f, 5.0f,
                                    1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f,
                                    matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secId, 0
                                );
                            }
                            pipeline.uploadAxisQuads(secId, axisPtr, 2, false);
                            pipeline.uploadSubVoxelQuads(secId, subPtr, 2, false);
                        }

                        assertEquals(40, pipeline.sectionTable().loadedSectionCount());
                        assertEquals(80, pipeline.allocatedAxisQuadCount());
                        assertEquals(80, pipeline.allocatedSubVoxelQuadCount());
                        assertEquals(80, pipeline.allocatedClusterCount());
                        assertTrue(pipeline.axisQuadCapacity() >= 80);
                        assertTrue(pipeline.subVoxelQuadCapacity() >= 80);
                        assertTrue(pipeline.clusterCapacity() >= 80);
                        assertTrue(pipeline.bufferResizeCount() > 0);
                        assertTrue(resizedBuffers.contains("axisQuadBuffer"));
                        assertTrue(resizedBuffers.contains("subVoxelQuadBuffer"));
                        assertTrue(resizedBuffers.contains("clusterMetaBuffer"));

                        pipeline.frameState().updateLookAtPerspective(
                            8.0, 68.5, 25.0, 8.0, 68.5, 25.0,
                            0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f,
                            (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f
                        );
                        pipeline.frameState().setLightingAndTiming(
                            0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 1.0f, 0
                        );
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        assertTrue(pipeline.stagingSlotCapacityBytes() > 4096L);
                        assertTrue(resizedBuffers.contains("sectionTableBuffer"));
                        assertTrue(resizedBuffers.contains("stagingRing"));

                        // Remove 25 sections and upload 20 new ones -> verify slot reuse
                        for (int i = 0; i < 25; i++) {
                            pipeline.removeSectionGeometry(sectionIds[i]);
                            pipeline.sectionTable().unloadSectionById(sectionIds[i]);
                        }
                        assertEquals(15, pipeline.sectionTable().loadedSectionCount());
                        assertEquals(30, pipeline.allocatedAxisQuadCount());
                        assertEquals(30, pipeline.allocatedSubVoxelQuadCount());
                        assertEquals(30, pipeline.allocatedClusterCount());

                        int axisCapBeforeReuse = pipeline.axisQuadCapacity();
                        int subCapBeforeReuse = pipeline.subVoxelQuadCapacity();
                        int clusterCapBeforeReuse = pipeline.clusterCapacity();

                        for (int i = 0; i < 20; i++) {
                            int secId = pipeline.sectionTable().loadSection(
                                100 + i, 4, 100 + i, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                            );
                            for (int q = 0; q < 2; q++) {
                                PackedAxisQuadLayout.write(
                                    axisPtr + (long) q * PackedAxisQuadLayout.SIZE_BYTES,
                                    q * 2, 0, 4, 2, 2, 3, false, 0, matRed, 0, secId, 0
                                );
                                SubVoxelQuadLayout.write(
                                    subPtr + (long) q * SubVoxelQuadLayout.SIZE_BYTES,
                                    6.0f + q * 2.0f, 3.0f, 5.0f,
                                    1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f,
                                    matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secId, 0
                                );
                            }
                            pipeline.uploadAxisQuads(secId, axisPtr, 2, false);
                            pipeline.uploadSubVoxelQuads(secId, subPtr, 2, false);
                        }

                        assertEquals(35, pipeline.sectionTable().loadedSectionCount());
                        assertEquals(70, pipeline.allocatedAxisQuadCount());
                        assertEquals(70, pipeline.allocatedSubVoxelQuadCount());
                        assertEquals(70, pipeline.allocatedClusterCount());
                        assertEquals(axisCapBeforeReuse, pipeline.axisQuadCapacity());
                        assertEquals(subCapBeforeReuse, pipeline.subVoxelQuadCapacity());
                        assertEquals(clusterCapBeforeReuse, pipeline.clusterCapacity());

                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                    } finally {
                        MemoryUtil.nmemFree(axisPtr);
                        MemoryUtil.nmemFree(subPtr);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }

    private static void setupVanillaTarget(GlTexture2D colorTex, GlTexture2D depthTex, GlFramebuffer fbo) {
        colorTex.allocateImmutable(1, GL11C.GL_RGBA8, WIDTH, HEIGHT);
        colorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
        colorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

        depthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, WIDTH, HEIGHT);
        depthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
        depthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

        fbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, colorTex, 0);
        fbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, depthTex, 0);
        fbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        fbo.assertComplete();
    }

    private static void renderAndReadCenter(
        MvpRenderPipeline pipeline,
        GlFramebuffer vanillaFbo,
        GlTexture2D vanillaColorTex,
        GlTexture2D vanillaDepthTex,
        GlTexture2D blockAtlas,
        double camX,
        double camY,
        double camZ,
        float[] view,
        float[] proj,
        int frameIdx,
        FloatBuffer clearColorBuf,
        FloatBuffer clearDepthBuf,
        ByteBuffer colorReadback,
        FloatBuffer depthReadback
    ) {
        clearColorBuf.position(0).limit(4);
        clearDepthBuf.position(0).limit(1);
        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);

        pipeline.frameState().updateFromMatrices(camX, camY, camZ, camX, camY, camZ, view, view, proj);
        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1 + frameIdx, 0.0f, 1.0f, frameIdx);
        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
        GL11C.glFinish();

        colorReadback.clear();
        depthReadback.clear();
        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback);
        GL45C.glGetTextureImage(vanillaDepthTex.id(), 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, depthReadback);
    }

    private static void assertSkyPixel(ByteBuffer colorReadback, FloatBuffer depthReadback, int px, int py) {
        int idx = (py * WIDTH + px) * 4;
        int r = colorReadback.get(idx) & 0xFF;
        int g = colorReadback.get(idx + 1) & 0xFF;
        int b = colorReadback.get(idx + 2) & 0xFF;
        float depth = depthReadback.get(py * WIDTH + px);
        assertEquals(Math.round(SKY_R * 255.0f), r, 3, "Sky R mismatch at (" + px + "," + py + ")");
        assertEquals(Math.round(SKY_G * 255.0f), g, 3, "Sky G mismatch at (" + px + "," + py + ")");
        assertEquals(Math.round(SKY_B * 255.0f), b, 3, "Sky B mismatch at (" + px + "," + py + ")");
        assertEquals(1.0f, depth, 1e-6f, "Sky depth must remain 1.0 at (" + px + "," + py + ")");
    }

    private static int[] projectWorldPointToPixel(MvpRenderPipeline pipeline, double wx, double wy, double wz) {
        var fs = pipeline.frameState();
        float rx = (float) (wx - fs.camBlockX()) - fs.camFracX();
        float ry = (float) (wy - fs.camBlockY()) - fs.camFracY();
        float rz = (float) (wz - fs.camBlockZ()) - fs.camFracZ();
        float[] m = fs.currViewProj();
        float cx = m[0] * rx + m[4] * ry + m[8] * rz + m[12];
        float cy = m[1] * rx + m[5] * ry + m[9] * rz + m[13];
        float cw = m[3] * rx + m[7] * ry + m[11] * rz + m[15];
        float ndcX = cx / cw;
        float ndcY = cy / cw;
        int px = Math.max(0, Math.min(WIDTH - 1, (int) ((ndcX * 0.5f + 0.5f) * WIDTH)));
        int py = Math.max(0, Math.min(HEIGHT - 1, (int) ((ndcY * 0.5f + 0.5f) * HEIGHT)));
        return new int[]{px, py};
    }

    private static float projectCamRelReversedZ(MvpRenderPipeline pipeline, float rx, float ry, float rz) {
        float[] m = pipeline.frameState().currViewProj();
        float cz = m[2] * rx + m[6] * ry + m[10] * rz + m[14];
        float cw = m[3] * rx + m[7] * ry + m[11] * rz + m[15];
        return cz / cw;
    }

    private static GlTexture2D createSyntheticBlockAtlas() {
        GlTexture2D atlas = new GlTexture2D();
        atlas.allocateImmutable(1, GL11C.GL_RGBA8, ATLAS_SIZE, ATLAS_SIZE);
        atlas.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
        atlas.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

        ByteBuffer pixels = MemoryUtil.memAlloc(ATLAS_SIZE * ATLAS_SIZE * 4);
        try {
            int half = ATLAS_SIZE / 2;
            for (int y = 0; y < ATLAS_SIZE; y++) {
                for (int x = 0; x < ATLAS_SIZE; x++) {
                    int r, g, b, a;
                    if (x < half && y < half) {
                        // Quadrant (0,0): opaque red
                        r = 220;
                        g = 30;
                        b = 30;
                        a = 255;
                    } else if (x >= half && y < half) {
                        // Quadrant (1,0): opaque green
                        r = 30;
                        g = 220;
                        b = 30;
                        a = 255;
                    } else if (x < half) {
                        // Quadrant (0,1): cutout (border alpha=0, center 50% alpha=255 cyan)
                        int lx = x;
                        int ly = y - half;
                        boolean inCenter = lx >= half / 4 && lx < (half * 3) / 4
                            && ly >= half / 4 && ly < (half * 3) / 4;
                        if (inCenter) {
                            r = 30;
                            g = 200;
                            b = 240;
                            a = 255;
                        } else {
                            r = 255;
                            g = 0;
                            b = 255;
                            a = 0;
                        }
                    } else {
                        // Quadrant (1,1): opaque white
                        r = 255;
                        g = 255;
                        b = 255;
                        a = 255;
                    }
                    pixels.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
                }
            }
            pixels.flip();
            atlas.uploadSubImage(0, 0, 0, ATLAS_SIZE, ATLAS_SIZE, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        } finally {
            MemoryUtil.memFree(pixels);
        }
        return atlas;
    }

    @Test
    void vanillaSixDirShadingCaveLightAndNonBlowoutSrgb() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-lighting-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matWhite = pipeline.materialRegistry().registerAtlasSprite(
                        "test:white", 0.5f, 0.5f, 0.5f, 0.5f, 0.0f
                    );

                    // Section 1: sunlit sky=15, block=0
                    int secSun = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    // Section 2: pitch dark cave sky=0, block=0
                    int secCave = pipeline.sectionTable().loadSection(
                        1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(0, 0)
                    );
                    // Section 3: torch lit cave sky=0, block=12
                    int secTorch = pipeline.sectionTable().loadSection(
                        2, 4, 0, SectionInfoLayout.encodeUniformLightEntry(0, 12)
                    );

                    long ptr = MemoryUtil.nmemAlloc(4L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // +Y face (shade=1.0): x in [5,9], y=2 (plane y=3 -> world 67), z in [1,5]
                        PackedAxisQuadLayout.write(ptr, 5, 2, 1, 4, 4, 1, false, 0, matWhite, 0, secSun, 0);
                        // +Z face (shade=0.8): x in [10,14], y in [2,6] (world 66..70), z=3 (plane z=4)
                        PackedAxisQuadLayout.write(ptr + PackedAxisQuadLayout.SIZE_BYTES, 10, 2, 3, 4, 4, 3, false, 0, matWhite, 0, secSun, 0);
                        // +X face (shade=0.6): x=14 (plane x=15), y in [2,6], z in [1,5]
                        PackedAxisQuadLayout.write(ptr + 2L * PackedAxisQuadLayout.SIZE_BYTES, 14, 2, 1, 4, 4, 5, false, 0, matWhite, 0, secSun, 0);
                        // -Y face (shade=0.5): x in [12,15], y=6 (plane y=6 -> world 70), z in [6,9] (unoccluded by +Z at z=4)
                        PackedAxisQuadLayout.write(ptr + 3L * PackedAxisQuadLayout.SIZE_BYTES, 12, 6, 6, 3, 3, 0, false, 0, matWhite, 0, secSun, 0);
                        pipeline.uploadAxisQuads(secSun, ptr, 4, false);

                        // Cave +Z face (sky=0, block=0) at x in [18..22], y in [66..70], z=4
                        PackedAxisQuadLayout.write(ptr, 2, 2, 3, 4, 4, 3, false, 0, matWhite, 0, secCave, 0);
                        pipeline.uploadAxisQuads(secCave, ptr, 1, false);

                        // Torch +Z face (sky=0, block=12) at x in [32..36], y in [66..70], z=4
                        PackedAxisQuadLayout.write(ptr, 0, 2, 3, 4, 4, 3, false, 0, matWhite, 0, secTorch, 0);
                        pipeline.uploadAxisQuads(secTorch, ptr, 1, false);
                    } finally {
                        MemoryUtil.nmemFree(ptr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Frame 0: camera above looking forward-down so x in [4..36] all sit inside 70-deg FOV
                        CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, -0.35f, -0.94f, 0.0f, 1.0f, 0.0f, view);
                        double camX = 20.0, camY = 78.0, camZ = 28.0;
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(camX, camY, camZ, camX, camY, camZ, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 1.0f, 0);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback);

                        int[] pxPosY = projectWorldPointToPixel(pipeline, 7.0, 67.0, 3.0);
                        int[] pxPosZ = projectWorldPointToPixel(pipeline, 12.0, 68.0, 4.0);
                        int[] pxPosX = projectWorldPointToPixel(pipeline, 15.0, 68.0, 3.0);
                        int[] pxCave = projectWorldPointToPixel(pipeline, 20.0, 68.0, 4.0);
                        int[] pxTorch = projectWorldPointToPixel(pipeline, 34.0, 68.0, 4.0);

                        int rPosY = colorReadback.get((pxPosY[1] * WIDTH + pxPosY[0]) * 4) & 0xFF;
                        int rPosZ = colorReadback.get((pxPosZ[1] * WIDTH + pxPosZ[0]) * 4) & 0xFF;
                        int rPosX = colorReadback.get((pxPosX[1] * WIDTH + pxPosX[0]) * 4) & 0xFF;

                        // Frame 1: camera below looking up-forward at -Y face (z in [6,9])
                        CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.45f, -0.89f, 0.0f, 1.0f, 0.0f, view);
                        double camY2 = 64.0, camZ2 = 16.0;
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(13.5, camY2, camZ2, 13.5, camY2, camZ2, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 2, 0.0f, 1.0f, 1);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                        ByteBuffer colorReadback2 = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                        try {
                            GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback2);
                            int[] pxNegY = projectWorldPointToPixel(pipeline, 13.5, 70.0, 7.5);
                            int rNegY = colorReadback2.get((pxNegY[1] * WIDTH + pxNegY[0]) * 4) & 0xFF;

                            assertEquals(255, rPosY, 3, "Sunlit +Y white must be 255 without blowout");
                            assertEquals(204, rPosZ, 4, "Sunlit +Z white must be ~204 (0.8)");
                            assertEquals(153, rPosX, 4, "Sunlit +X white must be ~153 (0.6)");
                            assertEquals(128, rNegY, 4, "Sunlit -Y white must be ~128 (0.5)");
                            assertTrue(rPosY > rPosZ && rPosZ > rPosX && rPosX > rNegY,
                                "Expected +Y > +Z > +X > -Y, got " + rPosY + "," + rPosZ + "," + rPosX + "," + rNegY);
                        } finally {
                            MemoryUtil.memFree(colorReadback2);
                        }

                        int caveIdx = (pxCave[1] * WIDTH + pxCave[0]) * 4;
                        int caveR = colorReadback.get(caveIdx) & 0xFF;
                        int caveG = colorReadback.get(caveIdx + 1) & 0xFF;
                        int caveB = colorReadback.get(caveIdx + 2) & 0xFF;
                        assertTrue(caveR < 35 && caveG < 35 && caveB < 35,
                            "Expected dark cave pixel, got RGB=(" + caveR + "," + caveG + "," + caveB + ")");

                        int torchIdx = (pxTorch[1] * WIDTH + pxTorch[0]) * 4;
                        int torchR = colorReadback.get(torchIdx) & 0xFF;
                        int torchG = colorReadback.get(torchIdx + 1) & 0xFF;
                        int torchB = colorReadback.get(torchIdx + 2) & 0xFF;
                        assertTrue(torchR > 130 && torchR > torchG && torchG > torchB,
                            "Expected warm torchlight pixel, got RGB=(" + torchR + "," + torchG + "," + torchB + ")");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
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
    void fourMipCutoutWhiteRgbAlphaZeroEliminatesWhiteDots() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-leaf-whitedot-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D leafAtlas = createFourMipWhiteTransparentLeafAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matLeaf = pipeline.materialRegistry().registerAtlasSprite(
                        "test:leaf_cutout", 0.0f, 0.0f, 0.5f, 0.5f, 0.5f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    // 4x4 leaf cutout axis quad at distance ~20m so analytic mip LOD > 0
                    long ptr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        int flags = PackedAxisQuadLayout.packFlags(true, 0);
                        PackedAxisQuadLayout.write(ptr, 6, 6, 4, 4, 4, 3, false, flags, matLeaf, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, ptr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(ptr);
                    }

                    double camX = 8.0, camY = 72.0, camZ = 25.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, leafAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );

                        int greenLeafPixels = 0;
                        int whiteDotPixels = 0;
                        for (int i = 0; i < WIDTH * HEIGHT; i++) {
                            int r = colorReadback.get(i * 4) & 0xFF;
                            int g = colorReadback.get(i * 4 + 1) & 0xFF;
                            int b = colorReadback.get(i * 4 + 2) & 0xFF;
                            if (g > 100 && g > r + 40 && g > b + 40) {
                                greenLeafPixels++;
                            }
                            if (r > 190 && g > 190 && b > 190) {
                                whiteDotPixels++;
                            }
                        }
                        assertTrue(greenLeafPixels > 20, "Expected green leaf cutout pixels, got " + greenLeafPixels);
                        assertEquals(0, whiteDotPixels, "Expected 0 white-dot bleed pixels on 4-mip leaf cutout");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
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
    void uploadsGeometryFromBackgroundThreadsViaWorkerStagingPoolAndRendersPixels() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-worker-staging-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 256, 256, 64, 64L * 1024L, null, false, 64L * 1024L
                );
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int secAxis = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    int secSub = pipeline.sectionTable().loadSection(
                        1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    WorkerStagingPool pool = pipeline.workerStagingPool();
                    ExecutorService workers = Executors.newFixedThreadPool(2);
                    try {
                        List<Callable<WorkerStagingPool.Slice>> jobs = List.of(
                            () -> {
                                WorkerStagingPool.Slice slice = new WorkerStagingPool.Slice();
                                assertTrue(pool.tryClaimSlice(PackedAxisQuadLayout.SIZE_BYTES, PackedAxisQuadLayout.ALIGNMENT, slice));
                                try {
                                    PackedAxisQuadLayout.write(
                                        slice.writePtr,
                                        2, 2, 4, 4, 4, 3, false, 0, matRed, 0, secAxis, 0
                                    );
                                    pool.commitSlice(slice, MvpRenderPipeline.LAYER_1A_AXIS, 0L, secAxis);
                                    return slice;
                                } finally {
                                    pool.finishWrite(slice);
                                }
                            },
                            () -> {
                                WorkerStagingPool.Slice slice = new WorkerStagingPool.Slice();
                                assertTrue(pool.tryClaimSlice(SubVoxelQuadLayout.SIZE_BYTES, SubVoxelQuadLayout.ALIGNMENT, slice));
                                try {
                                    SubVoxelQuadLayout.write(
                                        slice.writePtr,
                                        2.0f, 2.0f, 5.0f,
                                        4.0f, 0.0f, 0.0f,
                                        0.0f, 4.0f, 0.0f,
                                        matGreen,
                                        0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                                        0, secSub, 0
                                    );
                                    pool.commitSlice(slice, MvpRenderPipeline.LAYER_1B_SUBVOXEL, 0L, secSub);
                                    return slice;
                                } finally {
                                    pool.finishWrite(slice);
                                }
                            }
                        );

                        List<Future<WorkerStagingPool.Slice>> futures = workers.invokeAll(jobs);
                        WorkerStagingPool.Slice axisSlice = futures.get(0).get();
                        WorkerStagingPool.Slice subSlice = futures.get(1).get();

                        pipeline.uploadQuadsFromWorkerStaging(
                            secAxis, MvpRenderPipeline.LAYER_1A_AXIS, false, axisSlice.slot, axisSlice.bufferOffset, 1
                        );
                        pipeline.uploadQuadsFromWorkerStaging(
                            secSub, MvpRenderPipeline.LAYER_1B_SUBVOXEL, false, subSlice.slot, subSlice.bufferOffset, 1
                        );
                    } finally {
                        workers.shutdownNow();
                    }

                    double camX = 12.0, camY = 68.0, camZ = 28.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        for (int frame = 0; frame < 3; frame++) {
                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, frame, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            assertEquals(0, pool.pendingCompletionCount(), "completionQueue must be drained every frame");
                        }
                        assertEquals(1L, pool.totalFlushCount(), "All worker writes in frame 0 must issue exactly 1 flush");

                        int[] axisPx = projectWorldPointToPixel(pipeline, 4.0, 68.0, 5.0);
                        int[] subPx = projectWorldPointToPixel(pipeline, 20.0, 68.0, 5.0);
                        int axisIdx = (axisPx[1] * WIDTH + axisPx[0]) * 4;
                        int subIdx = (subPx[1] * WIDTH + subPx[0]) * 4;

                        assertTrue((colorReadback.get(axisIdx) & 0xFF) >= 160 && (colorReadback.get(axisIdx + 1) & 0xFF) < 70);
                        assertTrue((colorReadback.get(subIdx + 1) & 0xFF) >= 160 && (colorReadback.get(subIdx) & 0xFF) < 70);
                        assertSkyPixel(colorReadback, depthReadback, 4, HEIGHT - 4);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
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
    void idleFrameDefragmentationCompactsFragmentedBuffersAndPreservesRenderedPixels() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-idle-defrag-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );

                    int secHole0 = pipeline.sectionTable().loadSection(10, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secVis1 = pipeline.sectionTable().loadSection(0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secHole2 = pipeline.sectionTable().loadSection(11, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secVis3 = pipeline.sectionTable().loadSection(1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));

                    long axisPtr = MemoryUtil.nmemAlloc(6L * PackedAxisQuadLayout.SIZE_BYTES);
                    long subPtr = MemoryUtil.nmemAlloc(4L * SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        for (int i = 0; i < 6; i++) {
                            PackedAxisQuadLayout.write(
                                axisPtr + (long) i * PackedAxisQuadLayout.SIZE_BYTES,
                                0, 0, 0, 1, 1, 3, false, 0, matRed, 0, secHole0, 0
                            );
                        }
                        for (int i = 0; i < 4; i++) {
                            SubVoxelQuadLayout.write(
                                subPtr + (long) i * SubVoxelQuadLayout.SIZE_BYTES,
                                0.0f, 0.0f, 5.0f, 1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f,
                                matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secHole0, 0
                            );
                        }
                        pipeline.uploadAxisQuads(secHole0, axisPtr, 4, false);
                        pipeline.uploadSubVoxelQuads(secHole0, subPtr, 3, false);

                        // Visible cluster 1: 2 red axis quads + 1 green subvoxel quad
                        PackedAxisQuadLayout.write(axisPtr, 1, 2, 4, 3, 3, 3, false, 0, matRed, 0, secVis1, 0);
                        PackedAxisQuadLayout.write(
                            axisPtr + PackedAxisQuadLayout.SIZE_BYTES,
                            4, 2, 4, 2, 3, 3, false, 0, matRed, 0, secVis1, 0
                        );
                        pipeline.uploadAxisQuads(secVis1, axisPtr, 2, false);
                        SubVoxelQuadLayout.write(
                            subPtr,
                            7.0f, 2.0f, 5.0f, 3.0f, 0.0f, 0.0f, 0.0f, 3.0f, 0.0f,
                            matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secVis1, 0
                        );
                        pipeline.uploadSubVoxelQuads(secVis1, subPtr, 1, false);

                        // Hole 2
                        for (int i = 0; i < 6; i++) {
                            PackedAxisQuadLayout.write(
                                axisPtr + (long) i * PackedAxisQuadLayout.SIZE_BYTES,
                                0, 0, 0, 1, 1, 3, false, 0, matRed, 0, secHole2, 0
                            );
                        }
                        for (int i = 0; i < 4; i++) {
                            SubVoxelQuadLayout.write(
                                subPtr + (long) i * SubVoxelQuadLayout.SIZE_BYTES,
                                0.0f, 0.0f, 5.0f, 1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f,
                                matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secHole2, 0
                            );
                        }
                        pipeline.uploadAxisQuads(secHole2, axisPtr, 5, false);
                        pipeline.uploadSubVoxelQuads(secHole2, subPtr, 4, false);

                        // Visible cluster 3: 2 red axis quads + 2 green subvoxel quads
                        PackedAxisQuadLayout.write(axisPtr, 1, 2, 4, 3, 3, 3, false, 0, matRed, 0, secVis3, 0);
                        PackedAxisQuadLayout.write(
                            axisPtr + PackedAxisQuadLayout.SIZE_BYTES,
                            4, 2, 4, 2, 3, 3, false, 0, matRed, 0, secVis3, 0
                        );
                        pipeline.uploadAxisQuads(secVis3, axisPtr, 2, false);
                        SubVoxelQuadLayout.write(
                            subPtr,
                            7.0f, 2.0f, 5.0f, 3.0f, 0.0f, 0.0f, 0.0f, 3.0f, 0.0f,
                            matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secVis3, 0
                        );
                        SubVoxelQuadLayout.write(
                            subPtr + SubVoxelQuadLayout.SIZE_BYTES,
                            10.0f, 2.0f, 5.0f, 2.0f, 0.0f, 0.0f, 0.0f, 3.0f, 0.0f,
                            matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secVis3, 0
                        );
                        pipeline.uploadSubVoxelQuads(secVis3, subPtr, 2, false);
                    } finally {
                        MemoryUtil.nmemFree(axisPtr);
                        MemoryUtil.nmemFree(subPtr);
                    }

                    // Fragment both buffers by freeing secHole0 and secHole2
                    pipeline.removeSectionGeometry(secHole0);
                    pipeline.removeSectionGeometry(secHole2);
                    assertEquals(3, pipeline.axisQuadFreeSegmentCount());
                    assertEquals(3, pipeline.subVoxelQuadFreeSegmentCount());

                    double camX = 14.0, camY = 67.5, camZ = 28.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer beforeColor = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer beforeDepth = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    ByteBuffer afterColor = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer afterDepth = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Frame 0 has dirty edits (uploads + removals), so auto defrag does not run yet
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, beforeColor, beforeDepth
                        );
                        assertEquals(0L, pipeline.defragMoveCount());

                        // Run idle frames -> auto defragIdleStep compacts holes down to 1 trailing free segment
                        for (int f = 1; f <= 3; f++) {
                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, f, clearColorBuf, clearDepthBuf, afterColor, afterDepth
                            );
                        }
                        assertTrue(pipeline.defragMoveCount() >= 4L, "Expected >= 4 defrag moves, got " + pipeline.defragMoveCount());
                        assertEquals(1, pipeline.axisQuadFreeSegmentCount());
                        assertEquals(1, pipeline.subVoxelQuadFreeSegmentCount());

                        // Verify pixel-for-pixel identical color and depth after defragmentation
                        assertEquals(0, beforeColor.compareTo(afterColor), "Color pixels changed after defragmentation");
                        for (int p = 0; p < WIDTH * HEIGHT; p++) {
                            assertEquals(beforeDepth.get(p), afterDepth.get(p), 1e-6f, "Depth mismatch at pixel " + p);
                        }
                    } finally {
                        MemoryUtil.memFree(beforeColor);
                        MemoryUtil.memFree(beforeDepth);
                        MemoryUtil.memFree(afterColor);
                        MemoryUtil.memFree(afterDepth);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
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
    void exactDirtySpanDmaAndGpuFrustumPlusSectionVisCull() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-cull-dma-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );

                    int secVis = pipeline.sectionTable().loadSection(0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secBulk = pipeline.sectionTable().loadSection(5, 4, 5, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secBehind = pipeline.sectionTable().loadSection(0, 4, 10, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secHidden = pipeline.sectionTable().loadSection(1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));

                    long bulkPtr = MemoryUtil.nmemAlloc(400L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // secVis: 1 red quad at (4..10, 4..10, 5)
                        PackedAxisQuadLayout.write(bulkPtr, 4, 4, 4, 6, 6, 3, false, 0, matRed, 0, secVis, 0);
                        pipeline.uploadAxisQuads(secVis, bulkPtr, 1, false);

                        // secBulk: 400 quads in middle of buffer to create a wide index gap
                        for (int i = 0; i < 400; i++) {
                            PackedAxisQuadLayout.write(
                                bulkPtr + (long) i * PackedAxisQuadLayout.SIZE_BYTES,
                                0, 0, 0, 1, 1, 3, false, 0, matGreen, 0, secBulk, 0
                            );
                        }
                        pipeline.uploadAxisQuads(secBulk, bulkPtr, 400, false);

                        // secBehind: behind camera (z = 160 + 5, camZ = 20 looking -Z) -> GPU frustum culled
                        PackedAxisQuadLayout.write(bulkPtr, 4, 4, 4, 6, 6, 3, false, 0, matGreen, 0, secBehind, 0);
                        pipeline.uploadAxisQuads(secBehind, bulkPtr, 1, false);

                        // secHidden: in front at x=18..24, hidden via SectionVisibilityPredicate
                        PackedAxisQuadLayout.write(bulkPtr, 2, 4, 4, 6, 6, 3, false, 0, matGreen, 0, secHidden, 0);
                        pipeline.uploadAxisQuads(secHidden, bulkPtr, 1, false);
                    } finally {
                        MemoryUtil.nmemFree(bulkPtr);
                    }

                    pipeline.updateVisibleSections((sx, sy, sz) -> sx != 1);
                    assertEquals(3, pipeline.lastVisibleSectionCount());

                    double camX = 12.0, camY = 71.0, camZ = 24.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );

                        // Verify secVis rendered red, secHidden stayed sky, and no green leaked from secBehind/secHidden
                        int[] pxVis = projectWorldPointToPixel(pipeline, 7.0, 71.0, 5.0);
                        int[] pxHid = projectWorldPointToPixel(pipeline, 21.0, 71.0, 5.0);
                        int visIdx = (pxVis[1] * WIDTH + pxVis[0]) * 4;
                        assertTrue((colorReadback.get(visIdx) & 0xFF) >= 160 && (colorReadback.get(visIdx + 1) & 0xFF) < 70);
                        assertSkyPixel(colorReadback, depthReadback, pxHid[0], pxHid[1]);

                        // Free secVis (slot 0) and secHidden (high slot 402), re-upload 1 quad at slot 0 + 1 quad at high slot
                        pipeline.removeSectionGeometry(secVis);
                        pipeline.removeSectionGeometry(secHidden);
                        long onePtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                        try {
                            PackedAxisQuadLayout.write(onePtr, 4, 4, 4, 6, 6, 3, false, 0, matRed, 0, secVis, 0);
                            pipeline.uploadAxisQuads(secVis, onePtr, 1, false);
                            PackedAxisQuadLayout.write(onePtr, 2, 4, 4, 6, 6, 3, false, 0, matGreen, 0, secHidden, 0);
                            pipeline.uploadAxisQuads(secHidden, onePtr, 1, false);
                        } finally {
                            MemoryUtil.nmemFree(onePtr);
                        }

                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        // Exact dirty spans must NOT copy the 400 middle quads (400 * 12 = 4800B); total DMA stays < 2048B
                        assertTrue(
                            pipeline.lastFrameDmaBytes() < 2048L,
                            "Expected exact dirty-span DMA < 2048B without middle gap copy, got " + pipeline.lastFrameDmaBytes()
                        );
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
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

    private static GlTexture2D createFourMipWhiteTransparentLeafAtlas() {
        GlTexture2D atlas = new GlTexture2D();
        atlas.allocateImmutable(4, GL11C.GL_RGBA8, ATLAS_SIZE, ATLAS_SIZE);
        atlas.setFilter(GL11C.GL_LINEAR_MIPMAP_LINEAR, GL11C.GL_LINEAR);
        atlas.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

        for (int level = 0; level < 4; level++) {
            int size = ATLAS_SIZE >> level;
            int spriteSize = size / 2;
            ByteBuffer pixels = MemoryUtil.memAlloc(size * size * 4);
            try {
                for (int y = 0; y < size; y++) {
                    for (int x = 0; x < size; x++) {
                        int r = 255, g = 255, b = 255, a = 0;
                        if (x < spriteSize && y < spriteSize) {
                            boolean inLeafCore = x >= spriteSize / 4 && x < (spriteSize * 3) / 4
                                && y >= spriteSize / 4 && y < (spriteSize * 3) / 4;
                            if (inLeafCore) {
                                r = 25;
                                g = 185;
                                b = 35;
                                a = 255;
                            } else {
                                // Pure white RGB under alpha=0 (classic MC foliage PNG trap)
                                r = 255;
                                g = 255;
                                b = 255;
                                a = 0;
                            }
                        }
                        pixels.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
                    }
                }
                pixels.flip();
                atlas.uploadSubImage(level, 0, 0, size, size, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
            } finally {
                MemoryUtil.memFree(pixels);
            }
        }
        return atlas;
    }

    @Test
    void sixDirectionBackfaceBucketCullingSkipsBackfacingAxisClusters() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-backface-bucket-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );

                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // Front-facing +Z (faceDir 3) green quad at z=5 (plane z=6)
                        PackedAxisQuadLayout.write(qPtr, 4, 4, 5, 8, 8, 3, false, 0, matGreen, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 4f, 4f, 6f, 12f, 12f, 6f);

                        // Back-facing -Z (faceDir 2) red quad in front at z=10 (plane z=10, camZ=20)
                        PackedAxisQuadLayout.write(qPtr, 4, 4, 10, 8, 8, 2, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 2, false, 4f, 4f, 10f, 12f, 12f, 10f);

                        // Back-facing +X (faceDir 5) red quad at x=10 (plane x=11 >= camX=8)
                        PackedAxisQuadLayout.write(qPtr, 10, 4, 4, 4, 8, 5, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 5, false, 11f, 4f, 4f, 11f, 12f, 8f);

                        // Back-facing -X (faceDir 4) red quad at x=4 (plane x=4 <= camX=8)
                        PackedAxisQuadLayout.write(qPtr, 4, 4, 4, 4, 8, 4, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 4, false, 4f, 4f, 4f, 4f, 12f, 8f);

                        // Back-facing +Y (faceDir 1) red quad at y=10 (plane y=75 >= camY=72)
                        PackedAxisQuadLayout.write(qPtr, 4, 10, 4, 8, 4, 1, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 1, false, 4f, 11f, 4f, 12f, 11f, 8f);

                        // Back-facing -Y (faceDir 0) red quad at y=4 (plane y=68 <= camY=72)
                        PackedAxisQuadLayout.write(qPtr, 4, 4, 4, 8, 4, 0, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 0, false, 4f, 4f, 4f, 12f, 4f, 8f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 72.0, camZ = 20.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );

                        assertEquals(5, pipeline.lastCulledBackfaceCount(),
                            "Expected all 5 back-facing axis clusters to be culled");

                        int[] centerPx = projectWorldPointToPixel(pipeline, 8.0, 72.0, 6.0);
                        int cIdx = (centerPx[1] * WIDTH + centerPx[0]) * 4;
                        int r = colorReadback.get(cIdx) & 0xFF;
                        int g = colorReadback.get(cIdx + 1) & 0xFF;
                        int b = colorReadback.get(cIdx + 2) & 0xFF;
                        assertTrue(g >= 160 && r < 70 && b < 70,
                            "Expected front-facing green quad to be visible (back-facing red culled), got RGB=("
                                + r + "," + g + "," + b + ")");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void distantLeafSolidificationPromotesToPass3aOpaqueWithZeroWhiteHolesAndNearStaysCutout() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-leaf-solidify-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D leafAtlas = createFourMipWhiteTransparentLeafAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);
                    assertEquals(16.0f, pipeline.leafSolidifyDistance());

                    int matLeaf = pipeline.materialRegistry().registerAtlasSprite(
                        "test:oak_leaves", 0.0f, 0.0f, 0.5f, 0.5f, 0.5f
                    );

                    int secNear = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    int secFar = pipeline.sectionTable().loadSection(
                        0, 4, -1, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        int leafFlags = PackedAxisQuadLayout.packFlags(true, 0, true);
                        // Near leaf: world x in [2..6], y in [68..72], z=15 -> dist to cam (8,70,25) = 10m < 16m (Pass 3b Cutout)
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 14, 4, 4, 3, false, leafFlags, matLeaf, 0, secNear, 0);
                        pipeline.uploadAxisQuads(secNear, qPtr, 1, true, 3, true, 2f, 4f, 15f, 6f, 8f, 15f);

                        // Distant leaf: world x in [10..15], y in [67..73], z=-7 -> dist to cam (8,70,25) = 32m >= 16m (Pass 3a Opaque)
                        PackedAxisQuadLayout.write(qPtr, 10, 3, 8, 5, 6, 3, false, leafFlags, matLeaf, 0, secFar, 0);
                        pipeline.uploadAxisQuads(secFar, qPtr, 1, true, 3, true, 10f, 3f, 9f, 15f, 9f, 9f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 25.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, leafAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, leafAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );

                        assertEquals(2, pipeline.lastTotalLeafQuadCount());
                        assertEquals(1, pipeline.lastPromotedLeafQuadCount());

                        // Near leaf tile center -> green; near leaf transparent corner -> sky blue (alpha-tested in Pass 3b)
                        int[] nearCenter = projectWorldPointToPixel(pipeline, 3.5, 69.5, 15.0);
                        int[] nearBorder = projectWorldPointToPixel(pipeline, 2.15, 68.15, 15.0);
                        int ncIdx = (nearCenter[1] * WIDTH + nearCenter[0]) * 4;
                        assertTrue((colorReadback.get(ncIdx + 1) & 0xFF) > (colorReadback.get(ncIdx) & 0xFF) + 50,
                            "Near leaf center should render green");
                        assertSkyPixel(colorReadback, depthReadback, nearBorder[0], nearBorder[1]);

                        // Distant leaf tile center & transparent border MUST both render opaque green (solidified in Pass 3a, zero white holes!)
                        int[] farCenter = projectWorldPointToPixel(pipeline, 12.5, 69.5, -7.0);
                        int[] farBorder = projectWorldPointToPixel(pipeline, 10.15, 67.15, -7.0);
                        for (int[] px : new int[][]{farCenter, farBorder}) {
                            int idx = (px[1] * WIDTH + px[0]) * 4;
                            int r = colorReadback.get(idx) & 0xFF;
                            int g = colorReadback.get(idx + 1) & 0xFF;
                            int b = colorReadback.get(idx + 2) & 0xFF;
                            float d = depthReadback.get(px[1] * WIDTH + px[0]);
                            assertTrue(g >= 110 && r < 60 && b < 60,
                                "Distant solidified leaf must render opaque green without white holes, got RGB=("
                                    + r + "," + g + "," + b + ")");
                            assertTrue(d > 0.0f && d < 1.0f, "Distant solidified leaf must write depth < 1.0");
                        }
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void stochasticAlphaModeRendersCleanlyWithZeroGlErrors() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-stochastic-alpha-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    assertFalse(pipeline.isStochasticAlphaEnabled());
                    pipeline.setStochasticAlphaEnabled(true);
                    assertTrue(pipeline.isStochasticAlphaEnabled());

                    int matCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:cutout_cyan", 0.0f, 0.5f, 0.5f, 0.5f, 0.5f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        int flags = PackedAxisQuadLayout.packFlags(true, 0, false);
                        PackedAxisQuadLayout.write(qPtr, 4, 4, 4, 8, 8, 3, false, flags, matCutout, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, true, 3, false, 4f, 4f, 5f, 12f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 72.0, camZ = 15.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        for (int frame = 0; frame < 3; frame++) {
                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, frame, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                        }
                        int[] centerPx = projectWorldPointToPixel(pipeline, 8.5, 72.5, 5.0);
                        int[] borderPx = projectWorldPointToPixel(pipeline, 4.15, 68.15, 5.0);
                        int cIdx = (centerPx[1] * WIDTH + centerPx[0]) * 4;
                        assertTrue((colorReadback.get(cIdx + 2) & 0xFF) >= 160 && (colorReadback.get(cIdx) & 0xFF) < 70,
                            "Expected cyan center under stochasticAlpha=true");
                        assertSkyPixel(colorReadback, depthReadback, borderPx[0], borderPx[1]);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void twoPassHiZOcclusionAndCameraPanDisocclusionHasZeroMissingPixels() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-2pass-hiz-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    // Cluster 0: Large near green wall at z=10 (plane z=11), x in [4..12], y in [2..14] (world y [66..78])
                    // Cluster 1: Far red quad at z=2 (plane z=3), x in [7..9], y in [7..9] (world y [71..73])
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 4, 2, 10, 8, 12, 3, false, 0, matGreen, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 4f, 2f, 11f, 12f, 14f, 11f);

                        PackedAxisQuadLayout.write(qPtr, 7, 7, 2, 2, 2, 3, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 7f, 7f, 3f, 9f, 9f, 3f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(90.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer cntReadback = MemoryUtil.memAllocInt(18);
                    IntBuffer visReadback = MemoryUtil.memAllocInt(4);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Frame 0: cam at (8, 72, 20), hasPrevHiZ=false -> seeds prevHiZ with near green wall
                        pipeline.frameState().updateFromMatrices(8.0, 72.0, 20.0, 8.0, 72.0, 20.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 1.0f, 0);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        cntReadback.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntReadback);
                        assertEquals(2, cntReadback.get(5), "Frame 0 has no prevHiZ -> both clusters pass Pass 2a");
                        assertEquals(0, cntReadback.get(6));
                        assertEquals(0, cntReadback.get(17), "Frame 0 skips Pass 2b Hi-Z (candCount==0) and builds End-Hi-Z to seed prevHiZ");

                        // Frame 1: slight move to (8.05, 72, 20), far red quad STILL occluded by near green wall
                        pipeline.frameState().updateFromMatrices(8.05, 72.0, 20.0, 8.0, 72.0, 20.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 2, 0.0f, 1.0f, 1);
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        cntReadback.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntReadback);
                        assertEquals(1, cntReadback.get(5), "Frame 1 Pass 2a must keep only near wall");
                        assertEquals(1, cntReadback.get(7), "Frame 1 Pass 2a must place occluded far quad in DisoccludedCandidates");
                        assertEquals(0, cntReadback.get(6), "Frame 1 Pass 2b must confirm far quad remains occluded");
                        assertEquals(1, cntReadback.get(17), "Frame 1 end Hi-Z must be skipped when pass2bVis==0 && cutout==0");

                        // Frame 2: pan camera sideways to (19.0, 72, 20) -> prevHiZ still saw far quad occluded at (8.05,72,20),
                        // so Pass 2a queues it as disoccluded candidate, Pass 2b catches it in [N1, N1+N2) with zero pop-in!
                        pipeline.frameState().updateFromMatrices(19.0, 72.0, 20.0, 8.05, 72.0, 20.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 3, 0.0f, 1.0f, 2);
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        cntReadback.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntReadback);
                        assertEquals(1, cntReadback.get(5), "Frame 2 Pass 2a must draw near wall (N1=1)");
                        assertEquals(1, cntReadback.get(7), "Frame 2 Pass 2a must place disoccluded far quad into candidates");
                        assertEquals(1, cntReadback.get(6), "Frame 2 Pass 2b must recover disoccluded far quad (N2=1)");
                        assertEquals(2, cntReadback.get(4), "Total visible clusters N1+N2 must equal 2");
                        assertEquals(0, cntReadback.get(17), "Frame 2 end Hi-Z must rebuild when pass2bOpaque > 0");

                        visReadback.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.visibleClusterBuffer().id(), 0L, visReadback);
                        assertEquals(0, visReadback.get(0), "VisibleClusterBuffer[0] must be near wall cluster 0");
                        assertEquals(1, visReadback.get(1), "VisibleClusterBuffer[N1] must be disoccluded far quad cluster 1");

                        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback);
                        GL45C.glGetTextureImage(vanillaDepthTex.id(), 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, depthReadback);

                        int[] farPx = projectWorldPointToPixel(pipeline, 8.0, 72.0, 3.0);
                        int farIdx = (farPx[1] * WIDTH + farPx[0]) * 4;
                        int r = colorReadback.get(farIdx) & 0xFF;
                        int g = colorReadback.get(farIdx + 1) & 0xFF;
                        int b = colorReadback.get(farIdx + 2) & 0xFF;
                        float d = depthReadback.get(farPx[1] * WIDTH + farPx[0]);
                        assertTrue(r >= 160 && g < 70 && b < 70,
                            "Disoccluded far quad must render red with zero missing pixels, got RGB=("
                                + r + "," + g + "," + b + ")");
                        assertTrue(d > 0.0f && d < 1.0f, "Disoccluded far quad must write valid depth");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(cntReadback);
                        MemoryUtil.memFree(visReadback);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void compactionC2BitExactReadbackMultiDrawIndirectCountAndSubgroupCompile() throws Exception {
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

            window = GLFW.glfwCreateWindow(135, 97, "iris-mvp-c2-compaction-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                // 1. Verify BOTH Shared-Memory fallback and Subgroup paths compile cleanly in GL 4.6 Core
                GlslPreprocessor pre = new GlslPreprocessor((cur, inc) -> {
                    String path = inc.startsWith("shaders/") ? inc : "shaders/" + inc;
                    try (InputStream in = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream(path)) {
                        if (in == null) {
                            return null;
                        }
                        return new GlslPreprocessor.ResolvedInclude(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                });
                GlShaderCompiler compiler = new GlShaderCompiler(pre);
                String compactSrc;
                try (InputStream in = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream("shaders/cull/compact_prims.comp")) {
                    assertNotNull(in);
                    compactSrc = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                int sharedMemProg = compiler.compileCompute(
                    "shaders/cull/compact_prims.comp", compactSrc, Map.of(), false, false
                );
                assertTrue(sharedMemProg != 0);
                GL20C.glDeleteProgram(sharedMemProg);

                GlShaderCompiler.SubgroupSupport sgSupport = GlShaderCompiler.SubgroupSupport.detectFromCurrentContext();
                if (sgSupport.isSupported()) {
                    int subgroupProg = compiler.compileCompute(
                        "shaders/cull/compact_prims.comp", compactSrc, Map.of(), false, true
                    );
                    assertTrue(subgroupProg != 0);
                    GL20C.glDeleteProgram(subgroupProg);
                }

                // 2. Test NPOT (135x97) Hi-Z + C2 GPU compaction bit-exact readback against GpuCompactionReference
                final int npotW = 135;
                final int npotH = 97;
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(npotW, npotH)
                ) {
                    vanillaColorTex.allocateImmutable(1, GL11C.GL_RGBA8, npotW, npotH);
                    vanillaColorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaColorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    vanillaDepthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, npotW, npotH);
                    vanillaDepthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaDepthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    vanillaFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, vanillaColorTex, 0);
                    vanillaFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, vanillaDepthTex, 0);
                    vanillaFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    vanillaFbo.assertComplete();

                    pipeline.setProfilingEnabled(true);
                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:cutout", 0.0f, 0.5f, 0.5f, 0.5f, 0.5f
                    );

                    // Multiple sections at distinct distances -> distinct Front-to-Back bands
                    int secNear = pipeline.sectionTable().loadSection(0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));   // z in [0..16]
                    int secMid = pipeline.sectionTable().loadSection(0, 4, -2, SectionInfoLayout.encodeUniformLightEntry(15, 0));   // z in [-32..-16]
                    int secFar = pipeline.sectionTable().loadSection(0, 4, -6, SectionInfoLayout.encodeUniformLightEntry(15, 0));   // z in [-96..-80]

                    long axPtr = MemoryUtil.nmemAlloc(4L * PackedAxisQuadLayout.SIZE_BYTES);
                    long subPtr = MemoryUtil.nmemAlloc(3L * SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        // Cluster 0: secFar L1a opaque (3 quads) -> dist ~ 95m -> band 5
                        for (int i = 0; i < 3; i++) {
                            PackedAxisQuadLayout.write(axPtr + (long) i * PackedAxisQuadLayout.SIZE_BYTES,
                                6 + i, 6, 4, 1, 2, 3, false, 0, matRed, 0, secFar, 0);
                        }
                        pipeline.uploadAxisQuads(secFar, axPtr, 3, false);

                        // Cluster 1: secNear L1a opaque (2 quads) -> dist ~ 10m -> band 2
                        for (int i = 0; i < 2; i++) {
                            PackedAxisQuadLayout.write(axPtr + (long) i * PackedAxisQuadLayout.SIZE_BYTES,
                                4 + i, 6, 4, 1, 2, 3, false, 0, matGreen, 0, secNear, 0);
                        }
                        pipeline.uploadAxisQuads(secNear, axPtr, 2, false);

                        // Cluster 2: secMid L1b opaque (2 quads) -> dist ~ 42m -> band 4 -> slot 12
                        for (int i = 0; i < 2; i++) {
                            SubVoxelQuadLayout.write(subPtr + (long) i * SubVoxelQuadLayout.SIZE_BYTES,
                                8.0f + i, 6.0f, 5.0f, 1.0f, 0.0f, 0.0f, 0.0f, 2.0f, 0.0f,
                                matGreen, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secMid, 0);
                        }
                        pipeline.uploadSubVoxelQuads(secMid, subPtr, 2, false);

                        // Cluster 3: secNear L1b cutout (1 quad) -> slot 17
                        SubVoxelQuadLayout.write(subPtr,
                            11.0f, 6.0f, 5.0f, 2.0f, 0.0f, 0.0f, 0.0f, 2.0f, 0.0f,
                            matCutout, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0, secNear, SubVoxelQuadLayout.FLAG_CUTOUT);
                        pipeline.uploadSubVoxelQuads(secNear, subPtr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(axPtr);
                        MemoryUtil.nmemFree(subPtr);
                    }

                    // Reference expectation matching exact cluster upload order and camera at (8, 71, 15)
                    List<GpuCompactionReference.ClusterCandidate> refCandidates = List.of(
                        new GpuCompactionReference.ClusterCandidate(0, 0, 3, false, 90.0f, true, false), // band 5 (90m)
                        new GpuCompactionReference.ClusterCandidate(1, 0, 2, false, 10.0f, true, false), // band 2 (10m)
                        new GpuCompactionReference.ClusterCandidate(2, 1, 2, false, 42.0f, true, false), // band 4 L1b (slot 12)
                        new GpuCompactionReference.ClusterCandidate(3, 1, 1, true, 10.0f, true, false)   // cutout L1b (slot 17)
                    );
                    GpuCompactionReference.SimulationResult refSim =
                        GpuCompactionReference.simulateTwoPass(refCandidates, pipeline.clusterCapacity(), 4096);

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) npotW / (float) npotH, 0.05f, 512.0f, proj
                    );

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer cntBuf = MemoryUtil.memAllocInt(18);
                    IntBuffer cmdBuf = MemoryUtil.memAllocInt(MvpRenderPipeline.INDIRECT_COMMAND_COUNT * 4);
                    IntBuffer visBuf = MemoryUtil.memAllocInt(8);
                    IntBuffer primBuf = MemoryUtil.memAllocInt(16);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(8.0, 71.0, 15.0, 8.0, 71.0, 15.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, npotW, npotH, 1, 0.0f, 1.0f, 0);
                        pipeline.renderFrame(vanillaFbo.id(), npotW, npotH, blockAtlas.id());
                        GL11C.glFinish();

                        pipeline.profiler().pollAvailableResults();
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_2B_HIZ));
                        assertTrue(pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_2B_HIZ) >= 0.0);

                        cntBuf.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntBuf);
                        assertEquals(3, cntBuf.get(0), "Pass 2a opaque must pack 3 non-empty Front-to-Back draws");
                        assertEquals(1, cntBuf.get(1), "Pass 2a cutout must pack 1 non-empty draw");
                        assertEquals(4, cntBuf.get(4), "totalVisCount must equal 4");
                        assertEquals(0, cntBuf.get(8), "visibleOverflowCount must be 0");
                        assertEquals(8, cntBuf.get(12), "pass2aTotalPrims must equal 8");

                        visBuf.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.visibleClusterBuffer().id(), 0L, visBuf);
                        Set<Integer> uniqueClusters = new HashSet<>();
                        for (int i = 0; i < 4; i++) {
                            int cIdx = visBuf.get(i);
                            assertTrue(cIdx >= 0 && cIdx < 4, "Unexpected clusterIdx in VisibleClusterBuffer: " + cIdx);
                            uniqueClusters.add(cIdx);
                        }
                        assertEquals(4, uniqueClusters.size(), "All visible cluster IDs must be unique");

                        // Read back GPU DrawIndirectBuffer & CompactedPrimBuffer and verify bit-exact C2 VBufferWords
                        // and strict Front-to-Back band ordering (band 2 -> band 4 L1b -> band 5)
                        cmdBuf.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.drawIndirectBuffer().id(), 0L, cmdBuf);
                        primBuf.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.compactedPrimBuffer().id(), 0L, primBuf);

                        int opaqueDraws = cntBuf.get(0);
                        assertEquals(refSim.pass2aOpaqueCmds().size(), opaqueDraws);
                        for (int d = 0; d < opaqueDraws; d++) {
                            int cmdBase = (MvpRenderPipeline.CMD_INDEX_OPAQUE_2A_BASE + d) * 4;
                            int gpuCount = cmdBuf.get(cmdBase);
                            int gpuInstance = cmdBuf.get(cmdBase + 1);
                            int gpuFirst = cmdBuf.get(cmdBase + 2);
                            int gpuBaseInst = cmdBuf.get(cmdBase + 3);
                            GpuCompactionReference.IndirectCommand refCmd = refSim.pass2aOpaqueCmds().get(d);
                            assertEquals(refCmd.countVertices(), gpuCount);
                            assertEquals(1, gpuInstance);
                            assertEquals(refCmd.firstVertex(), gpuFirst);
                            assertEquals(0, gpuBaseInst);
                        }

                        // Verify every 32-bit word in CompactedPrimBuffer matches C2 layout and slot's expected cluster/prims
                        // Raw slot order in CompactedPrimBuffer is: slot 2 (c1, 2 prims), slot 5 (c0, 3 prims),
                        // slot 12 (c2, 2 prims), slot 21 (c3, 1 prim), while DrawIndirectBuffer orders draws
                        // strictly Front-to-Back by band (band 2 -> band 4 -> band 5).
                        int[] expectedClusterPerPrim = {1, 1, 0, 0, 0, 2, 2, 3};
                        int[] expectedLocalPrim = {0, 1, 0, 1, 2, 0, 1, 0};
                        boolean[] expectedCutout = {false, false, false, false, false, false, false, true};
                        int totalPrims = cntBuf.get(12);
                        assertEquals(8, totalPrims);
                        for (int p = 0; p < totalPrims; p++) {
                            int gpuWord = primBuf.get(p);
                            int visIdx = VBufferWord.unpackVisibleClusterIdx(gpuWord);
                            int localPrim = VBufferWord.unpackLocalPrimId(gpuWord);
                            boolean cutoutFlag = VBufferWord.unpackFlag(gpuWord);
                            assertTrue(visIdx >= 0 && visIdx < 4);
                            int gpuClusterIdx = visBuf.get(visIdx);
                            assertEquals(expectedClusterPerPrim[p], gpuClusterIdx, "Front-to-Back slot order mismatch at prim " + p);
                            assertEquals(expectedLocalPrim[p], localPrim);
                            assertEquals(expectedCutout[p], cutoutFlag);
                            assertEquals(
                                GpuCompactionReference.packVBufferWord(visIdx, expectedLocalPrim[p], expectedCutout[p]),
                                gpuWord
                            );
                        }
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(cntBuf);
                        MemoryUtil.memFree(cmdBuf);
                        MemoryUtil.memFree(visBuf);
                        MemoryUtil.memFree(primBuf);
                    }
                }

                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void rendersMultiBucketTextureArraysSingleBucketTilesAnimationAndBiome2dWithZeroGlErrors() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase2d-headless-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                GlCapabilityLimits.ValidationResult limits = GlCapabilityLimits.queryFromCurrentContext().validate();
                assertTrue(limits.passed(), "GL 4.6 limits failed: " + limits.failureReasons());

                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    vanillaColorTex.allocateImmutable(1, GL11C.GL_RGBA8, WIDTH, HEIGHT);
                    vanillaColorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaColorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    vanillaDepthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, WIDTH, HEIGHT);
                    vanillaDepthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaDepthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    vanillaFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, vanillaColorTex, 0);
                    vanillaFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, vanillaDepthTex, 0);
                    vanillaFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    vanillaFbo.assertComplete();

                    TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                    pipeline.setFusedResolveEnabled(false);

                    // Bucket 0 (16x16 uncompressed): animated 2-frame sprite (frame0 = red, frame1 = blue)
                    int animBase = buckets.allocateLayers(0, 2);
                    ByteBuffer frame0Buf = makeSolidRgba(16, 16, 255, 32, 32, 255);
                    ByteBuffer frame1Buf = makeSolidRgba(16, 16, 32, 32, 255, 255);
                    // Bucket 0 layer 2: white grass base texture (tinted by Biome2D grass layer 0)
                    int grassLayer = buckets.allocateLayers(0, 1);
                    ByteBuffer grassTexBuf = makeSolidRgba(16, 16, 255, 255, 255, 255);
                    // Bucket 2 (64x64 BC7 compressed when BPTC supported): cutout white center + alpha=0 border
                    int leafLayer = buckets.allocateLayers(2, 1);
                    ByteBuffer leafTexBuf = makeCutoutBorderRgba(64, 64, 255, 255, 255);
                    try {
                        buckets.uploadLayerRgba8(0, animBase, frame0Buf, false);
                        buckets.uploadLayerRgba8(0, animBase + 1, frame1Buf, false);
                        buckets.uploadLayerRgba8(0, grassLayer, grassTexBuf, true);
                        buckets.uploadLayerRgba8(2, leafLayer, leafTexBuf, true);
                    } finally {
                        MemoryUtil.memFree(frame0Buf);
                        MemoryUtil.memFree(frame1Buf);
                        MemoryUtil.memFree(grassTexBuf);
                        MemoryUtil.memFree(leafTexBuf);
                    }

                    int matAnimB0 = pipeline.materialRegistry().registerOrUpdate(
                        "test:anim_b0", 0, animBase, 2, 5.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED | MaterialEntryLayout.PBR_FLAG_INTERPOLATED_ANIM,
                        0.0f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );
                    int matGrassB0 = pipeline.materialRegistry().registerOrUpdate(
                        "test:grass_b0", 0, grassLayer, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.0f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );
                    int matLeafB2 = pipeline.materialRegistry().registerOrUpdate(
                        "test:leaf_b2", 2, leafLayer, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED
                            | (buckets.isBucketCompressed(2) ? MaterialEntryLayout.PBR_FLAG_BC7 : 0),
                        0.5f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );
                    // Legacy u_BlockAtlas material (PBR_FLAG_ARRAY_BACKED unset, BUCKET_LEGACY_ATLAS)
                    // Quadrant (0.5, 0) - (1.0, 0.5) in synthetic atlas is opaque green (0, 255, 0)
                    int matLegacy = pipeline.materialRegistry().registerOrUpdate(
                        "test:legacy_green", MaterialEntryLayout.BUCKET_LEGACY_ATLAS, 0, 1, 0.0f,
                        0, 0.0f, 0xFFFF_FFFF, 0.5f, 0.0f, 0.5f, 0.5f
                    );

                    // Populate Biome2D chunk (0, 0) with distinct grass (0xFF33E64D) and foliage (0xFFE69933)
                    int[] grassBiome = new int[256];
                    int[] foliageBiome = new int[256];
                    java.util.Arrays.fill(grassBiome, 0xFF33E64D);
                    java.util.Arrays.fill(foliageBiome, 0xFFE69933);
                    pipeline.biomeColorMap().queueChunkColorsArgb(0, 0, grassBiome, foliageBiome);

                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long axisPtr = MemoryUtil.nmemAlloc(3L * PackedAxisQuadLayout.SIZE_BYTES);
                    long subCutoutPtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        // Left quad [x=1..5, y=4..8, z=4(+1=5)]: animated Bucket 0 (single-bucket tile(s) + border)
                        PackedAxisQuadLayout.write(
                            axisPtr,
                            1, 4, 4, 4, 4, 3, false,
                            PackedAxisQuadLayout.packFlags(false, 0, false, PackedAxisQuadLayout.TINT_NONE),
                            matAnimB0, 0, secId, 0
                        );
                        // Middle-left quad [x=5..8, y=4..8, z=4(+1=5)]: grass Bucket 0 with tintType=1
                        PackedAxisQuadLayout.write(
                            axisPtr + PackedAxisQuadLayout.SIZE_BYTES,
                            5, 4, 4, 3, 4, 3, false,
                            PackedAxisQuadLayout.packFlags(false, 0, false, PackedAxisQuadLayout.TINT_GRASS),
                            matGrassB0, 0, secId, 0
                        );
                        // Right-adjacent quad [x=8..10, y=4..8, z=4(+1=5)]: legacy atlas green (forces multi-bucket tile at x=8!)
                        PackedAxisQuadLayout.write(
                            axisPtr + 2L * PackedAxisQuadLayout.SIZE_BYTES,
                            8, 4, 4, 2, 4, 3, false,
                            PackedAxisQuadLayout.packFlags(false, 0, false, PackedAxisQuadLayout.TINT_NONE),
                            matLegacy, 0, secId, 0
                        );
                        pipeline.uploadAxisQuads(secId, axisPtr, 3, false);

                        // Far-right cutout SubVoxelQuad [x=11..15, y=4..8, z=5]: Bucket 2 BC7 with tintType=2 foliage
                        SubVoxelQuadLayout.write(
                            subCutoutPtr,
                            11.0f, 4.0f, 5.0f,
                            4.0f, 0.0f, 0.0f,
                            0.0f, 4.0f, 0.0f,
                            matLeafB2,
                            0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                            PackedAxisQuadLayout.TINT_FOLIAGE,
                            secId,
                            SubVoxelQuadLayout.FLAG_CUTOUT
                        );
                        pipeline.uploadSubVoxelQuads(secId, subCutoutPtr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(axisPtr);
                        MemoryUtil.nmemFree(subCutoutPtr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer tileIndirectCmds = MemoryUtil.memAllocInt(6 * 4);
                    ByteBuffer rgbaReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Frame 0: currTick = 0, partialTick = 0.0 -> anim frame 0 (red)
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(8.0, 70.0, 14.0, 8.0, 70.0, 14.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 0, 0.0f, 1.0f, 0);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        tileIndirectCmds.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.tileDispatchIndirectBuffer().id(), 0L, tileIndirectCmds);
                        int b0Tiles = tileIndirectCmds.get(0);
                        int b2Tiles = tileIndirectCmds.get(2 * 4);
                        int multiTiles = tileIndirectCmds.get(5 * 4);
                        assertTrue(b0Tiles > 0, "Expected Pass 6a single-bucket 0 tiles > 0, got " + b0Tiles);
                        assertTrue(b2Tiles > 0, "Expected Pass 6a single-bucket 2 tiles > 0, got " + b2Tiles);
                        assertTrue(multiTiles > 0, "Expected Pass 6b multi-bucket/legacy tiles > 0, got " + multiTiles);

                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, vanillaFbo.id());
                        rgbaReadback.clear();
                        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaReadback);
                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);

                        // Sample animated Bucket 0 quad (left, around x=28, y=64): frame 0 = red dominant
                        int animPx0 = findSamplePixel(rgbaReadback, WIDTH, HEIGHT, 12, 42, 54, 74);
                        int[] rgbAnim0 = unpackRgb(rgbaReadback, animPx0);
                        assertTrue(rgbAnim0[0] > 200 && rgbAnim0[2] < 80,
                            "Expected frame 0 red on anim quad, got " + java.util.Arrays.toString(rgbAnim0));

                        // Sample grass quad with Biome2D layer 0 (0x33, 0xE6, 0x4D -> green dominant)
                        int grassPx = findSamplePixel(rgbaReadback, WIDTH, HEIGHT, 46, 62, 54, 74);
                        int[] rgbGrass = unpackRgb(rgbaReadback, grassPx);
                        assertTrue(rgbGrass[1] > 180 && rgbGrass[0] < 90 && rgbGrass[2] < 110,
                            "Expected Biome2D grass green tint, got " + java.util.Arrays.toString(rgbGrass));

                        // Sample legacy atlas green quad (0, 255, 0) shaded by +Z dirShade (0.8) & lightmap
                        int legacyPx = findSamplePixel(rgbaReadback, WIDTH, HEIGHT, 68, 78, 54, 74);
                        int[] rgbLegacy = unpackRgb(rgbaReadback, legacyPx);
                        assertTrue(rgbLegacy[1] > 150 && rgbLegacy[0] < 40 && rgbLegacy[2] < 40,
                            "Expected legacy u_BlockAtlas green fallback, got " + java.util.Arrays.toString(rgbLegacy));

                        // Sample BC7 Bucket 2 cutout foliage quad center (x=13.0 -> pixel x~115) with Biome2D layer 1 (0xE6, 0x99, 0x33 -> warm orange)
                        // and verify its alpha=0 cutout border (x=11.5 -> pixel x~100) discarded cleanly to sky!
                        int leafBorderPx = findSamplePixel(rgbaReadback, WIDTH, HEIGHT, 99, 101, 63, 65);
                        int[] rgbLeafBorder = unpackRgb(rgbaReadback, leafBorderPx);
                        assertTrue(rgbLeafBorder[2] > 200 && rgbLeafBorder[0] < 90,
                            "Expected BC7 Bucket 2 cutout border to discard to sky, got " + java.util.Arrays.toString(rgbLeafBorder));

                        int leafPx = findSamplePixel(rgbaReadback, WIDTH, HEIGHT, 112, 118, 58, 70);
                        int[] rgbLeaf = unpackRgb(rgbaReadback, leafPx);
                        assertTrue(rgbLeaf[0] > 170 && rgbLeaf[1] > 100 && rgbLeaf[1] < 200 && rgbLeaf[2] < 90,
                            "Expected Biome2D foliage tint on BC7 Bucket 2 cutout quad, got " + java.util.Arrays.toString(rgbLeaf));

                        // Frame 1: currTick = 5, partialTick = 0.0 -> anim frame 1 (blue) with ZERO texture upload!
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 5, 0.0f, 1.0f, 1);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, vanillaFbo.id());
                        rgbaReadback.clear();
                        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaReadback);
                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);

                        int[] rgbAnim1 = unpackRgb(rgbaReadback, animPx0);
                        assertTrue(rgbAnim1[2] > 200 && rgbAnim1[0] < 80,
                            "Expected frame 1 blue on anim quad at currTick=5, got " + java.util.Arrays.toString(rgbAnim1));
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(tileIndirectCmds);
                        MemoryUtil.memFree(rgbaReadback);
                    }
                }

                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void phase2EndToEndHeadlessGl46Verification() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase2-e2e-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                // 1. Live GL shader variant compilation check (USE_FP16, USE_SUBGROUP, SINGLE_BUCKET_ID, USE_TILE_LIST)
                GlslPreprocessor pre = new GlslPreprocessor((cur, inc) -> {
                    String path = inc.startsWith("shaders/") ? inc : "shaders/" + inc;
                    try (InputStream in = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream(path)) {
                        if (in == null) {
                            return null;
                        }
                        return new GlslPreprocessor.ResolvedInclude(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                });
                GlShaderCompiler compiler = new GlShaderCompiler(pre);
                String resolveSrc;
                String compactSrc;
                try (
                    InputStream rIn = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream("shaders/resolve/resolve_mvp.comp");
                    InputStream cIn = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream("shaders/cull/compact_prims.comp")
                ) {
                    assertNotNull(rIn);
                    assertNotNull(cIn);
                    resolveSrc = new String(rIn.readAllBytes(), StandardCharsets.UTF_8);
                    compactSrc = new String(cIn.readAllBytes(), StandardCharsets.UTF_8);
                }

                boolean fp16Supported = GlShaderCompiler.Fp16Support.detectFromCurrentContext().isSupported();
                boolean subgroupSupported = GlShaderCompiler.SubgroupSupport.detectFromCurrentContext().isSupported();
                int pSingle = compiler.compileCompute(
                    "shaders/resolve/resolve_mvp.comp",
                    resolveSrc,
                    Map.of("SINGLE_BUCKET_ID", "0", "USE_TILE_LIST", "1"),
                    fp16Supported,
                    false
                );
                int pMulti = compiler.compileCompute(
                    "shaders/resolve/resolve_mvp.comp",
                    resolveSrc,
                    Map.of("USE_TILE_LIST", "1"),
                    fp16Supported,
                    false
                );
                int pCompact = compiler.compileCompute(
                    "shaders/cull/compact_prims.comp",
                    compactSrc,
                    Map.of(),
                    false,
                    subgroupSupported
                );
                assertTrue(pSingle != 0 && pMulti != 0 && pCompact != 0);
                GL20C.glDeleteProgram(pSingle);
                GL20C.glDeleteProgram(pMulti);
                GL20C.glDeleteProgram(pCompact);

                // 2. Full Phase 2 pipeline execution (2A staging + 2B bucket/leaf + 2C Hi-Z + 2D arrays/BC7/Biome2D + 2E SparseLightPool)
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 1024, 1024, 256, 512L * 1024L, null, fp16Supported, 64L * 1024L, 2
                );
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    vanillaColorTex.allocateImmutable(1, GL11C.GL_RGBA8, WIDTH, HEIGHT);
                    vanillaColorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaColorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    vanillaDepthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, WIDTH, HEIGHT);
                    vanillaDepthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vanillaDepthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    vanillaFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, vanillaColorTex, 0);
                    vanillaFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, vanillaDepthTex, 0);
                    vanillaFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    vanillaFbo.assertComplete();

                    pipeline.setProfilingEnabled(true);
                    pipeline.setFusedResolveEnabled(false);
                    pipeline.setLeafSolidifyDistance(20.0f);

                    // 2D: Bucket 0 (16x16 white) + Bucket 2 (64x64 BC7 cutout leaf) + Biome2D foliage tint
                    TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                    int layerWhite = buckets.allocateLayers(0, 1);
                    ByteBuffer whiteImg = makeSolidRgba(16, 16, 255, 255, 255, 255);
                    try {
                        buckets.uploadLayerRgba8(0, layerWhite, whiteImg, true);
                    } finally {
                        MemoryUtil.memFree(whiteImg);
                    }
                    int matWhite = pipeline.materialRegistry().registerOrUpdate(
                        "test:white16", 0, layerWhite, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.0f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );

                    int layerLeaf = buckets.allocateLayers(2, 1);
                    ByteBuffer leafImg = makeCutoutBorderRgba(64, 64, 255, 255, 255);
                    try {
                        buckets.uploadLayerRgba8(2, layerLeaf, leafImg, true);
                    } finally {
                        MemoryUtil.memFree(leafImg);
                    }
                    int matLeaf = pipeline.materialRegistry().registerOrUpdate(
                        "test:leaf64", 2, layerLeaf, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED
                            | (buckets.isBucketCompressed(2) ? MaterialEntryLayout.PBR_FLAG_BC7 : 0),
                        0.5f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );

                    int[] grassCols = new int[256];
                    int[] foliageCols = new int[256];
                    java.util.Arrays.fill(grassCols, 0xFF33E64D);
                    java.util.Arrays.fill(foliageCols, 0xFF33D044);
                    for (int cz = -3; cz <= 2; cz++) {
                        for (int cx = -1; cx <= 2; cx++) {
                            pipeline.biomeColorMap().queueChunkColorsArgb(cx, cz, grassCols, foliageCols);
                        }
                    }

                    // 2E: Load 4 sections with maxLightPages=2 to verify uniform 0-page, eviction, and 8-tap cross-section light
                    int camSecX = 0;
                    int camSecY = 4;
                    int camSecZ = 1;
                    int secFar = pipeline.sectionTable().loadSection(10, 4, 10, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secLeft = pipeline.sectionTable().loadSection(0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secRight = pipeline.sectionTable().loadSection(1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secUniform = pipeline.sectionTable().loadSection(0, 4, -2, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secOccluded = pipeline.sectionTable().loadSection(0, 4, -1, SectionInfoLayout.encodeUniformLightEntry(15, 0));

                    byte[] farLight = new byte[SparseLightPoolManager.PAGE_VOXELS];
                    java.util.Arrays.fill(farLight, 0, 2048, SectionInfoLayout.packLightByte(8, 0));
                    java.util.Arrays.fill(farLight, 2048, 4096, SectionInfoLayout.packLightByte(0, 8));
                    pipeline.updateSectionLight(secFar, farLight, camSecX, camSecY, camSecZ);
                    assertEquals(1, pipeline.allocatedLightPages());

                    // secLeft: dark (0,0) everywhere EXCEPT right boundary x=15,z=5 has warm block light (0,15)
                    byte[] leftLight = new byte[SparseLightPoolManager.PAGE_VOXELS];
                    java.util.Arrays.fill(leftLight, SectionInfoLayout.packLightByte(0, 0));
                    for (int ly = 0; ly < 16; ly++) {
                        leftLight[SectionInfoLayout.voxelIndex(15, ly, 5)] = SectionInfoLayout.packLightByte(0, 15);
                    }
                    pipeline.updateSectionLight(secLeft, leftLight, camSecX, camSecY, camSecZ);

                    // secRight: dark (0,0) everywhere EXCEPT x in [0..3],z=5 has full sky light (15,0) -> evicts secFar!
                    byte[] rightLight = new byte[SparseLightPoolManager.PAGE_VOXELS];
                    java.util.Arrays.fill(rightLight, SectionInfoLayout.packLightByte(0, 0));
                    for (int ly = 0; ly < 16; ly++) {
                        for (int lx = 0; lx <= 3; lx++) {
                            rightLight[SectionInfoLayout.voxelIndex(lx, ly, 5)] = SectionInfoLayout.packLightByte(15, 0);
                        }
                    }
                    pipeline.updateSectionLight(secRight, rightLight, camSecX, camSecY, camSecZ);
                    assertEquals(2, pipeline.allocatedLightPages());
                    assertEquals(1L, pipeline.lightEvictionCount());
                    assertEquals(-1, pipeline.lightPool().pageIndexForSection(secFar));
                    assertFalse(SectionInfoLayout.isPageAllocated(pipeline.sectionTable().lightEntry(secFar)));

                    // Uniform section allocates 0 pages
                    pipeline.updateUniformSectionLight(secUniform, 15, 0);
                    assertEquals(2, pipeline.allocatedLightPages());

                    // Geometry:
                    // - secLeft: +Z wall x in [4..16], y in [2..8], z=4 (face z=5) + backface -Z quad (culled in 2B)
                    // - secRight: +Z wall x in [0..4], y in [2..8], z=4 (face z=5)
                    // - secUniform (z in [-32..-16]): far leaf quad beyond 20m -> solidified to opaque (2B) via WorkerStagingPool (2A)
                    // - secOccluded (z in [-16..0]): hidden behind secLeft wall -> Hi-Z occluded (2C)
                    long leftPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long backPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long rightPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long occPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(leftPtr, 4, 2, 4, 12, 4, 3, false, 0, matWhite, 0, secLeft, 0);
                        pipeline.uploadAxisQuads(secLeft, leftPtr, 1, false, 3, false, 4f, 2f, 5f, 16f, 6f, 5f);

                        PackedAxisQuadLayout.write(backPtr, 4, 2, 4, 6, 4, 2, false, 0, matWhite, 0, secLeft, 0);
                        pipeline.uploadAxisQuads(secLeft, backPtr, 1, false, 2, false, 4f, 2f, 4f, 10f, 6f, 4f);

                        PackedAxisQuadLayout.write(rightPtr, 0, 2, 4, 4, 4, 3, false, 0, matWhite, 0, secRight, 0);
                        pipeline.uploadAxisQuads(secRight, rightPtr, 1, false, 3, false, 0f, 2f, 5f, 4f, 6f, 5f);

                        PackedAxisQuadLayout.write(occPtr, 6, 3, 4, 4, 2, 3, false, 0, matWhite, 0, secOccluded, 0);
                        pipeline.uploadAxisQuads(secOccluded, occPtr, 1, false, 3, false, 6f, 3f, 5f, 10f, 5f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(leftPtr);
                        MemoryUtil.nmemFree(backPtr);
                        MemoryUtil.nmemFree(rightPtr);
                        MemoryUtil.nmemFree(occPtr);
                    }

                    // 2A + 2B: Stage distant leaf quad in WorkerStagingPool
                    WorkerStagingPool wsp = pipeline.workerStagingPool();
                    WorkerStagingPool.Slice leafSlice = new WorkerStagingPool.Slice();
                    assertTrue(wsp.tryClaimSlice(PackedAxisQuadLayout.SIZE_BYTES, PackedAxisQuadLayout.ALIGNMENT, leafSlice));
                    try {
                        int leafFlags = PackedAxisQuadLayout.packFlags(true, 0, true, PackedAxisQuadLayout.TINT_FOLIAGE);
                        PackedAxisQuadLayout.write(leafSlice.writePtr, 8, 10, 8, 6, 5, 3, false, leafFlags, matLeaf, 0, secUniform, 0);
                        wsp.commitSlice(leafSlice, MvpRenderPipeline.LAYER_1A_AXIS, 0L, secUniform);
                    } finally {
                        wsp.finishWrite(leafSlice);
                    }
                    pipeline.uploadQuadsFromWorkerStaging(
                        secUniform, MvpRenderPipeline.LAYER_1A_AXIS, true, 3, true,
                        leafSlice.slot, leafSlice.bufferOffset, 1, 8f, 10f, 9f, 14f, 15f, 9f
                    );

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    ByteBuffer rgbaReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Frame 0: verify dark left region, cross-section blended boundary, bright right region
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(12.0, 68.5, 18.0, 12.0, 68.5, 18.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 0, 0.0f, 1.0f, 0);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, vanillaFbo.id());
                        rgbaReadback.clear();
                        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaReadback);
                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);

                        int[] pxDarkLeft = projectWorldPointToPixel(pipeline, 5.5, 68.5, 5.0);
                        int[] pxTorchLeft = projectWorldPointToPixel(pipeline, 15.5, 68.5, 5.0);
                        int[] pxBoundary = projectWorldPointToPixel(pipeline, 16.0, 68.5, 5.0);
                        int[] pxBrightRight = projectWorldPointToPixel(pipeline, 17.5, 68.5, 5.0);
                        int[] pxFarLeaf = projectWorldPointToPixel(pipeline, 11.0, 76.5, -23.0);

                        int[] rgbDark = unpackRgb(rgbaReadback, (pxDarkLeft[1] * WIDTH + pxDarkLeft[0]) * 4);
                        int[] rgbTorch = unpackRgb(rgbaReadback, (pxTorchLeft[1] * WIDTH + pxTorchLeft[0]) * 4);
                        int[] rgbBoundary = unpackRgb(rgbaReadback, (pxBoundary[1] * WIDTH + pxBoundary[0]) * 4);
                        int[] rgbRight = unpackRgb(rgbaReadback, (pxBrightRight[1] * WIDTH + pxBrightRight[0]) * 4);
                        int[] rgbLeaf = unpackRgb(rgbaReadback, (pxFarLeaf[1] * WIDTH + pxFarLeaf[0]) * 4);

                        assertTrue(rgbDark[0] < 45 && rgbDark[1] < 45 && rgbDark[2] < 45,
                            "Expected dark secLeft voxel (5,4,5), got " + java.util.Arrays.toString(rgbDark));
                        assertTrue(rgbTorch[0] > 180 && rgbTorch[0] > rgbTorch[2] + 20,
                            "Expected warm torchlight at secLeft boundary voxel x=15.5, got " + java.util.Arrays.toString(rgbTorch));
                        assertTrue(rgbBoundary[0] >= 90 && rgbBoundary[1] >= 90 && rgbBoundary[2] >= 90
                                && Math.abs(rgbBoundary[0] - rgbBoundary[2]) <= 15,
                            "Expected 8-tap cross-section blend at x=16.0 (50% secLeft block=15 + 50% secRight sky=15 -> neutral ~106), got "
                                + java.util.Arrays.toString(rgbBoundary));
                        assertTrue(rgbRight[0] > 180 && rgbRight[1] > 180 && rgbRight[2] > 180,
                            "Expected bright secRight sky light at x=17.5, got " + java.util.Arrays.toString(rgbRight));
                        assertTrue(rgbLeaf[1] > rgbLeaf[0] + 40 && rgbLeaf[1] > 100,
                            "Expected green tinted solidified leaf in secUniform, got " + java.util.Arrays.toString(rgbLeaf));

                        // Frame 1: Zero-rebuild single-voxel light update on secLeft (5,4,5) -> (sky=15, block=0)
                        pipeline.updateVoxelLight(secLeft, 5, 4, 5, 15, 0, camSecX, camSecY, camSecZ);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 1.0f, 1);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, vanillaFbo.id());
                        rgbaReadback.clear();
                        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaReadback);
                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);

                        int[] rgbLitAfterUpdate = unpackRgb(rgbaReadback, (pxDarkLeft[1] * WIDTH + pxDarkLeft[0]) * 4);
                        assertTrue(rgbLitAfterUpdate[0] > 150 && rgbLitAfterUpdate[1] > 150 && rgbLitAfterUpdate[2] > 150,
                            "Expected zero-rebuild voxel light update to illuminate (5,4,5), got "
                                + java.util.Arrays.toString(rgbLitAfterUpdate));

                        pipeline.profiler().pollAvailableResults();
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_4_TILE_CLASSIFY));
                        assertTrue(pipeline.lastPass4TimeMs() >= 0.0);
                        assertTrue(pipeline.lastCulledBackfaceCount() >= 1);
                        assertTrue(pipeline.lastPromotedLeafQuadCount() >= 1);
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(rgbaReadback);
                    }
                }

                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void survivesPollutedUnpackStateWithBoundTinyPboMultiBandIndirectSpdHiZAndProgramCache(@TempDir Path tempDir)
        throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-amd-unpack-repro-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                Path pipelineCacheDir = tempDir.resolve("pipeline-cache");
                Path customCacheDir = tempDir.resolve("custom-cache");
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 512, 512, 128, 64L * 1024L, pipelineCacheDir, false
                );

                try (
                    GlBuffer tinyPbo = new GlBuffer();
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer()
                ) {
                    tinyPbo.allocateImmutable(16L, 0);
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);

                    // Pollute GL context state with exact hs_err_pid9788.log Unifont/GUI unpack state + tiny bound PBO
                    polluteUnpackState(tinyPbo.id());

                    try (MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)) {
                        assertPollutedUnpackStatePreserved(tinyPbo.id());

                        // Host NIO buffer validation must reject undersized ByteBuffers cleanly
                        ByteBuffer undersized = MemoryUtil.memAlloc(4);
                        try {
                            assertThrows(
                                IllegalArgumentException.class,
                                () -> blockAtlas.uploadSubImage(
                                    0, 0, 0, 2, 2, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, undersized
                                )
                            );
                        } finally {
                            MemoryUtil.memFree(undersized);
                        }

                        // Upload 16x16 RGBA8 and 64x64 BC7-compressed texture array layers under polluted state
                        TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                        int layer16 = buckets.allocateLayers(0, 1);
                        int layer64 = buckets.allocateLayers(2, 1);
                        ByteBuffer img16 = makeSolidRgba(16, 16, 220, 40, 40, 255);
                        ByteBuffer img64 = makeCutoutBorderRgba(64, 64, 40, 220, 180);
                        try {
                            buckets.uploadLayerRgba8(0, layer16, img16, true);
                            assertDefaultUnpackState();

                            // Re-pollute before compressed BC7 bucket upload: staging upload + compressStagingToLayer must survive cleanly
                            polluteUnpackState(tinyPbo.id());
                            buckets.uploadLayerRgba8(2, layer64, img64, true);
                            assertDefaultUnpackState();
                        } finally {
                            MemoryUtil.memFree(img16);
                            MemoryUtil.memFree(img64);
                        }

                        // Re-pollute before renderFrame so Pass 1 BiomeColorMapManager + SectionGrid 3D sync + VanillaGlStateGuard
                        // execute under polluted state and restore the exact polluted vanilla unpack state + PBO binding.
                        polluteUnpackState(tinyPbo.id());

                        int matOpaque16 = pipeline.materialRegistry().registerOrUpdate(
                            "test:repro_16", 0, layer16, 1, 0.0f,
                            MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                            0.0f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                        );
                        int matCutout64 = pipeline.materialRegistry().registerOrUpdate(
                            "test:repro_64", 2, layer64, 1, 0.0f,
                            MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED
                                | (buckets.isBucketCompressed(2) ? MaterialEntryLayout.PBR_FLAG_BC7 : 0),
                            0.5f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                        );

                        // Queue BiomeColorMapManager dirty upload + load multi-band sections for SectionGrid 3D sync
                        int[] grass = new int[256];
                        int[] foliage = new int[256];
                        java.util.Arrays.fill(grass, 0xFF40D050);
                        java.util.Arrays.fill(foliage, 0xFF30B040);
                        pipeline.biomeColorMap().queueChunkColorsArgb(0, 0, grass, foliage);

                        int secNear = pipeline.sectionTable().loadSection(
                            0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                        );
                        int secFar = pipeline.sectionTable().loadSection(
                            0, 4, -6, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                        );

                        long axPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                        long subPtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                        try {
                            // Band 2 near opaque quad (z = 5)
                            PackedAxisQuadLayout.write(axPtr, 4, 4, 4, 4, 4, 3, false, 0, matOpaque16, 0, secNear, 0);
                            pipeline.uploadAxisQuads(secNear, axPtr, 1, false);

                            // Band 5 far opaque quad (z = -91) -> ensures opaqueDraws > 1
                            PackedAxisQuadLayout.write(axPtr, 10, 4, 4, 4, 4, 3, false, 0, matOpaque16, 0, secFar, 0);
                            pipeline.uploadAxisQuads(secFar, axPtr, 1, false);

                            // Cutout quad in Pass 3b -> ensures Pass 3b + End-Hi-Z SPD pyramid execute
                            SubVoxelQuadLayout.write(
                                subPtr,
                                9.0f, 4.0f, 5.0f,
                                3.0f, 0.0f, 0.0f,
                                0.0f, 3.0f, 0.0f,
                                matCutout64,
                                0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                                0, secNear, SubVoxelQuadLayout.FLAG_CUTOUT
                            );
                            pipeline.uploadSubVoxelQuads(secNear, subPtr, 1, true);
                        } finally {
                            MemoryUtil.nmemFree(axPtr);
                            MemoryUtil.nmemFree(subPtr);
                        }

                        float[] view = new float[16];
                        float[] proj = new float[16];
                        CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                        CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                            (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                        );

                        FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                        FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                        IntBuffer cntBuf = MemoryUtil.memAllocInt(18);
                        clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                        clearDepthBuf.put(0, 1.0f);
                        try {
                            for (int frame = 0; frame < 2; frame++) {
                                clearColorBuf.position(0).limit(4);
                                clearDepthBuf.position(0).limit(1);
                                GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                                GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);

                                pipeline.frameState().updateFromMatrices(
                                    8.0, 70.0, 16.0, 8.0, 70.0, 16.0, view, view, proj
                                );
                                pipeline.frameState().setLightingAndTiming(
                                    0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, frame, 0.0f, 1.0f, frame
                                );
                                pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                                assertPollutedUnpackStatePreserved(tinyPbo.id());
                            }
                            GL11C.glFinish();

                            cntBuf.clear();
                            GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntBuf);
                            int opaqueDraws = cntBuf.get(0);
                            assertTrue(opaqueDraws > 1, "Expected multi-band opaqueDraws > 1, got " + opaqueDraws);
                        } finally {
                            MemoryUtil.memFree(clearColorBuf);
                            MemoryUtil.memFree(clearDepthBuf);
                            MemoryUtil.memFree(cntBuf);
                        }
                    } finally {
                        GlPixelUnpackState.restoreDefaultUnpackState();
                    }

                    // Verify ProgramBinaryCache save/load, define change invalidation, and corrupt .glbin auto-recovery
                    GlShaderCompiler compiler = new GlShaderCompiler(new GlslPreprocessor((c, inc) -> null));
                    ProgramBinaryCache cache = new ProgramBinaryCache(customCacheDir);
                    String compSrc = """
                        #version 460 core
                        layout(local_size_x = 1, local_size_y = 1, local_size_z = 1) in;
                        layout(std430, binding = 0) writeonly buffer OutBuf { uint v; };
                        void main() {
                            v = uint(TEST_VAL);
                        }
                        """;
                    Map<String, String> defs1 = Map.of("TEST_VAL", "7");
                    Map<String, String> defs2 = Map.of("TEST_VAL", "13");

                    int prog1 = compiler.compileComputeCached(cache, "repro_cache.comp", compSrc, defs1, false);
                    int prog1Reloaded = compiler.compileComputeCached(cache, "repro_cache.comp", compSrc, defs1, false);
                    int prog2 = compiler.compileComputeCached(cache, "repro_cache.comp", compSrc, defs2, false);
                    assertTrue(prog1 > 0 && prog1Reloaded > 0 && prog2 > 0);
                    GL20C.glDeleteProgram(prog1);
                    GL20C.glDeleteProgram(prog1Reloaded);
                    GL20C.glDeleteProgram(prog2);

                    String final1 = GlShaderCompiler.injectDefinesAfterVersion(compSrc, defs1);
                    String final2 = GlShaderCompiler.injectDefinesAfterVersion(compSrc, defs2);
                    String key1 = ProgramBinaryCache.computeCacheKeyForCurrentContext(List.of(final1), defs1);
                    String key2 = ProgramBinaryCache.computeCacheKeyForCurrentContext(List.of(final2), defs2);
                    assertNotEquals(key1, key2);

                    if (GL11C.glGetInteger(GL41C.GL_NUM_PROGRAM_BINARY_FORMATS) > 0) {
                        Path bin1 = cache.cacheFileForKey(key1);
                        assertTrue(Files.isRegularFile(bin1));

                        // Corrupt header/truncated .glbin -> tryLoad deletes corrupt file and recompile auto-recovers
                        Files.write(bin1, new byte[]{0x01, 0x02, 0x03, 0x04});
                        assertEquals(0, cache.tryLoad(key1));
                        assertFalse(Files.exists(bin1), "Corrupt .glbin must be deleted on tryLoad failure");

                        int recovered = compiler.compileComputeCached(cache, "repro_cache.comp", compSrc, defs1, false);
                        assertTrue(recovered > 0);
                        assertTrue(Files.isRegularFile(bin1), "Auto-recovery must persist fresh valid .glbin");
                        GL20C.glDeleteProgram(recovered);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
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
    void nonBlockingCounterReadbackRingSubpassTimestampsAndCpuTimersWorkWithZeroErrors() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-perf-probe-headless-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);
                    pipeline.setFusedResolveEnabled(false);

                    TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                    int layer16 = buckets.allocateLayers(0, 1);
                    ByteBuffer img16 = makeSolidRgba(16, 16, 200, 120, 40, 255);
                    try {
                        buckets.uploadLayerRgba8(0, layer16, img16, true);
                    } finally {
                        MemoryUtil.memFree(img16);
                    }

                    int matOpaque = pipeline.materialRegistry().registerOrUpdate(
                        "test:probe_opaque", 0, layer16, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.0f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );
                    int matCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:probe_cutout", 0.5f, 0.0f, 0.5f, 0.5f, 0.5f
                    );

                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    long axPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long subPtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(axPtr, 4, 4, 4, 4, 4, 3, false, 0, matOpaque, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, axPtr, 1, false);

                        SubVoxelQuadLayout.write(
                            subPtr,
                            9.0f, 4.0f, 5.0f,
                            3.0f, 0.0f, 0.0f,
                            0.0f, 3.0f, 0.0f,
                            matCutout,
                            0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                            0, secId, SubVoxelQuadLayout.FLAG_CUTOUT
                        );
                        pipeline.uploadSubVoxelQuads(secId, subPtr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(axPtr);
                        MemoryUtil.nmemFree(subPtr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        for (int frame = 0; frame < 4; frame++) {
                            clearColorBuf.position(0).limit(4);
                            clearDepthBuf.position(0).limit(1);
                            GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                            GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);

                            pipeline.frameState().updateFromMatrices(
                                8.0, 70.0, 16.0, 8.0, 70.0, 16.0, view, view, proj
                            );
                            pipeline.frameState().setLightingAndTiming(
                                0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, frame, 0.0f, 1.0f, frame
                            );
                            pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        }
                        GL11C.glFinish();

                        assertTrue(pipeline.pollCounterReadback() >= 1);
                        pipeline.profiler().pollAvailableResults();

                        assertTrue(pipeline.lastTotalVisClusterCount() >= 2);
                        assertTrue(pipeline.lastPass2aVisCount() >= 2);
                        assertTrue(pipeline.lastPass2aTotalPrims() >= 2);
                        assertTrue(pipeline.lastPass2aCutoutPrims() >= 1);
                        assertTrue(pipeline.lastOpaque2aDraws() >= 1);
                        assertTrue(pipeline.lastCutout2aDraws() >= 1);

                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_UPLOAD_DEFRAG));
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_PREP_1));
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_COMPACT_1));
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_FIN_1));
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_P3B_1));
                        assertFalse(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_RES_CLEAR));
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_RES_6A));
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_RES_6B));
                        assertTrue(pipeline.getLastSortTimeMs(0) >= 0.0);
                        assertTrue(pipeline.getLastSortTimeMs(1) >= 0.0);

                        assertTrue(pipeline.lastGpuDispatchNs() > 0L);
                        assertTrue(pipeline.lastDefragOrResizeNs() >= 0L);
                        assertTrue(pipeline.lastFenceWaitNs() >= 0L);
                        assertTrue(pipeline.lastFrameResizes() >= 0);

                        // With profiling disabled (spikeLog-only mode), CPU breakdown timers still update
                        pipeline.setProfilingEnabled(false);
                        assertFalse(pipeline.profiler().isEnabled());
                        assertEquals(0, pipeline.lastTotalVisClusterCount());
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().setLightingAndTiming(
                            0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 4, 0.0f, 1.0f, 4
                        );
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                        assertTrue(pipeline.lastGpuDispatchNs() > 0L);
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages()
                );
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
    void removeSectionGeometryPerSectionLinkedListHandlesGrowthReplacementsAndEvictions() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-section-linkedlist-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                // Tiny initial maxSections=4 & maxClusters=4 so both sectionFirstCluster and clusterNextInSection grow
                MvpRenderPipeline.Config tinyCfg = new MvpRenderPipeline.Config(
                    4, 64, 64, 64, 4, 64L * 1024L, null, false, 64L * 1024L
                );
                try (MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, tinyCfg)) {
                    int mat = pipeline.materialRegistry().registerAtlasSprite(
                        "test:ll", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int uniformLight = SectionInfoLayout.encodeUniformLightEntry(15, 0);

                    // Load 6 sections -> grows SectionTableManager maxSections beyond 4
                    int[] secIds = new int[6];
                    for (int s = 0; s < 6; s++) {
                        secIds[s] = pipeline.sectionTable().loadSection(s, 4, 0, uniformLight);
                    }
                    assertTrue(pipeline.sectionTable().maxSections() >= 6);

                    // Each section uploads 200 axis quads (2 clusters of 128 + 72) -> grows clusterCapacity beyond 4
                    long ptr = MemoryUtil.nmemAlloc(200L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        for (int s = 0; s < 6; s++) {
                            for (int q = 0; q < 200; q++) {
                                PackedAxisQuadLayout.write(
                                    ptr + (long) q * PackedAxisQuadLayout.SIZE_BYTES,
                                    q & 15, 0, 0, 1, 1, 3, false, 0, mat, 0, secIds[s], 0
                                );
                            }
                            pipeline.uploadAxisQuads(secIds[s], ptr, 200, false);
                        }
                        assertEquals(1200, pipeline.allocatedAxisQuadCount());
                        assertEquals(12, pipeline.allocatedClusterCount());

                        // Replace section 2 (remove + re-upload smaller count)
                        pipeline.removeSectionGeometry(secIds[2]);
                        assertEquals(1000, pipeline.allocatedAxisQuadCount());
                        assertEquals(10, pipeline.allocatedClusterCount());
                        pipeline.uploadAxisQuads(secIds[2], ptr, 50, false);
                        assertEquals(1050, pipeline.allocatedAxisQuadCount());
                        assertEquals(11, pipeline.allocatedClusterCount());

                        // Trigger ring-grid wrap collision on section 0: (0 + 128, 4, 0) evicts section 0
                        int wrappedId = pipeline.sectionTable().loadSection(128, 4, 0, uniformLight);
                        pipeline.uploadAxisQuads(wrappedId, ptr, 10, false);
                        assertEquals(1050 - 200 + 10, pipeline.allocatedAxisQuadCount());

                        // Remove all remaining sections -> must reach exact 0 quads & 0 clusters
                        for (int s = 1; s < 6; s++) {
                            pipeline.removeSectionGeometry(secIds[s]);
                        }
                        pipeline.removeSectionGeometry(wrappedId);
                        assertEquals(0, pipeline.allocatedAxisQuadCount());
                        assertEquals(0, pipeline.allocatedClusterCount());
                    } finally {
                        MemoryUtil.nmemFree(ptr);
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
    void defragIdleStepEntersCooldownAfterZeroMoveCycleAndResumesOnSectionFree() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-defrag-cooldown-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)) {
                    int mat = pipeline.materialRegistry().registerAtlasSprite(
                        "test:defrag_cd", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int uniformLight = SectionInfoLayout.encodeUniformLightEntry(15, 0);
                    int secSmallHole = pipeline.sectionTable().loadSection(0, 4, 0, uniformLight);
                    int secLarge = pipeline.sectionTable().loadSection(1, 4, 0, uniformLight);
                    int secTail = pipeline.sectionTable().loadSection(2, 4, 0, uniformLight);

                    long ptr = MemoryUtil.nmemAlloc(16L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        for (int q = 0; q < 16; q++) {
                            PackedAxisQuadLayout.write(
                                ptr + (long) q * PackedAxisQuadLayout.SIZE_BYTES,
                                q & 15, 0, 0, 1, 1, 3, false, 0, mat, 0, secSmallHole, 0
                            );
                        }
                        // [2 quads hole][10 quads][4 quads] -> freeing 2-quad hole leaves a hole too small for 10 or 4!
                        pipeline.uploadAxisQuads(secSmallHole, ptr, 2, false);
                        pipeline.uploadAxisQuads(secLarge, ptr, 10, false);
                        pipeline.uploadAxisQuads(secTail, ptr, 4, false);
                    } finally {
                        MemoryUtil.nmemFree(ptr);
                    }

                    pipeline.removeSectionGeometry(secSmallHole);
                    assertEquals(2, pipeline.axisQuadFreeSegmentCount());
                    assertFalse(pipeline.isDefragExhausted());

                    // 1st defragIdleStep scans all active clusters, finds 0 valid relocations, and enters cooldown
                    int moves = pipeline.defragIdleStep(16);
                    assertEquals(0, moves);
                    assertTrue(pipeline.isDefragExhausted(), "defragIdleStep must enter cooldown after full 0-move cycle");

                    // Subsequent idle step skips scanning cleanly while exhausted
                    assertEquals(0, pipeline.defragIdleStep(16));
                    assertTrue(pipeline.isDefragExhausted());

                    // Removing secLarge frees a 10-quad range -> resets defragExhausted and allows secTail (4 quads) to compact!
                    pipeline.removeSectionGeometry(secLarge);
                    assertFalse(pipeline.isDefragExhausted(), "Freeing a quad range must reset defragExhausted");

                    int resumedMoves = pipeline.defragIdleStep(16);
                    assertEquals(1, resumedMoves, "secTail must relocate into freed space once cooldown resets");
                    assertEquals(1, pipeline.axisQuadFreeSegmentCount());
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
    void deferredStagingRingRetirementClosesNonBlockinglyWhenFencesSignal() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-mvp-retired-staging-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                // Tiny 2KB stagingSlotBytes so uploading 600 quads triggers stagingRing growth & retirement
                MvpRenderPipeline.Config tinyStagingCfg = new MvpRenderPipeline.Config(
                    64, 64, 1024, 1024, 64, 2048L, null, false, 64L * 1024L
                );
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, tinyStagingCfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int mat = pipeline.materialRegistry().registerAtlasSprite(
                        "test:retire", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int sec0 = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    long axPtr = MemoryUtil.nmemAlloc(600L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        for (int q = 0; q < 600; q++) {
                            PackedAxisQuadLayout.write(
                                axPtr + (long) q * PackedAxisQuadLayout.SIZE_BYTES,
                                q & 15, 0, 0, 1, 1, 3, false, 0, mat, 0, sec0, 0
                            );
                        }
                        // Render Frame 0 so old stagingRing gets a GPU fence on slot 0
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(8.0, 70.0, 16.0, 8.0, 70.0, 16.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.0f, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 0, 0.0f, 1.0f, 0);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());

                        // Upload 600 quads -> > 2KB dirty staging -> Frame 1 retires old ring instead of blocking close
                        pipeline.uploadAxisQuads(sec0, axPtr, 600, false);
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().setLightingAndTiming(0.0f, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 1.0f, 1);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        assertTrue(pipeline.lastFrameResizes() >= 1);

                        // Wait for GPU to signal old fence, then render Frame 2 -> retiredStagingRings drains to 0
                        GL11C.glFinish();
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().setLightingAndTiming(0.0f, 1.0f, 0.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 2, 0.0f, 1.0f, 2);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        assertEquals(0, pipeline.retiredStagingRingCount());
                    } finally {
                        MemoryUtil.nmemFree(axPtr);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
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

    private static void polluteUnpackState(int pboId) {
        GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, pboId);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 256);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 8);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 96);
        GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 16);
        GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 2);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 8);
    }

    private static void assertDefaultUnpackState() {
        assertEquals(0, GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING));
        assertEquals(0, GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH));
        assertEquals(0, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS));
        assertEquals(0, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS));
        assertEquals(0, GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT));
        assertEquals(0, GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES));
        assertEquals(4, GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT));
    }

    private static void assertPollutedUnpackStatePreserved(int expectedPboId) {
        assertEquals(expectedPboId, GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING));
        assertEquals(256, GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH));
        assertEquals(8, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS));
        assertEquals(96, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS));
        assertEquals(16, GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT));
        assertEquals(2, GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES));
        assertEquals(8, GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT));
    }

    @Test
    void step2ResolveFp16PlanarLightPromotedLeafAt16mAndPass4SkyWrite() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-step2-opt-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 1024, 1024, 256, 512L * 1024L, null, true, 64L * 1024L, 16
                );
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);
                    pipeline.setFusedResolveEnabled(false);
                    assertTrue(cfg.enableFp16());
                    assertEquals(16.0f, pipeline.leafSolidifyDistance());

                    TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                    int layerWhite = buckets.allocateLayers(0, 1);
                    ByteBuffer whiteImg = makeSolidRgba(16, 16, 255, 255, 255, 255);
                    try {
                        buckets.uploadLayerRgba8(0, layerWhite, whiteImg, true);
                    } finally {
                        MemoryUtil.memFree(whiteImg);
                    }
                    int matWhite = pipeline.materialRegistry().registerOrUpdate(
                        "test:step2_white", 0, layerWhite, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.0f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );

                    // 64x64 cutout leaf in bucket 2 with pure white (255,255,255,0) border & green core
                    int layerLeaf = buckets.allocateLayers(2, 1);
                    ByteBuffer leafImg = MemoryUtil.memAlloc(64 * 64 * 4);
                    try {
                        for (int y = 0; y < 64; y++) {
                            for (int x = 0; x < 64; x++) {
                                boolean inside = x >= 16 && x < 48 && y >= 16 && y < 48;
                                if (inside) {
                                    leafImg.put((byte) 25).put((byte) 185).put((byte) 35).put((byte) 255);
                                } else {
                                    leafImg.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 0);
                                }
                            }
                        }
                        leafImg.flip();
                        buckets.uploadLayerRgba8(2, layerLeaf, leafImg, true);
                    } finally {
                        MemoryUtil.memFree(leafImg);
                    }
                    int matLeaf = pipeline.materialRegistry().registerOrUpdate(
                        "test:step2_leaf64", 2, layerLeaf, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED
                            | (buckets.isBucketCompressed(2) ? MaterialEntryLayout.PBR_FLAG_BC7 : 0),
                        0.5f, 0xFFFF_FFFF, 0.0f, 0.0f, 1.0f, 1.0f
                    );

                    // Camera at (16, 68.5, 20) looking -Z:
                    // - secLeft (0,4,0) and secRight (1,4,0) share boundary at world x=16, z=5 -> dist = 15m
                    // - secMidLeaf (0,4,-1) at local z=15 (face world z=0) -> dist = 20m (>= 16m & < 24m -> promoted to Pass 3a!)
                    int camSecX = 1, camSecY = 4, camSecZ = 1;
                    int secLeft = pipeline.sectionTable().loadSection(0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secRight = pipeline.sectionTable().loadSection(1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
                    int secMidLeaf = pipeline.sectionTable().loadSection(0, 4, -1, SectionInfoLayout.encodeUniformLightEntry(15, 0));

                    byte[] leftLight = new byte[SparseLightPoolManager.PAGE_VOXELS];
                    java.util.Arrays.fill(leftLight, SectionInfoLayout.packLightByte(0, 0));
                    for (int ly = 0; ly < 16; ly++) {
                        leftLight[SectionInfoLayout.voxelIndex(14, ly, 5)] = SectionInfoLayout.packLightByte(0, 15);
                        leftLight[SectionInfoLayout.voxelIndex(15, ly, 5)] = SectionInfoLayout.packLightByte(0, 15);
                    }
                    pipeline.updateSectionLight(secLeft, leftLight, camSecX, camSecY, camSecZ);

                    byte[] rightLight = new byte[SparseLightPoolManager.PAGE_VOXELS];
                    java.util.Arrays.fill(rightLight, SectionInfoLayout.packLightByte(0, 0));
                    for (int ly = 0; ly < 16; ly++) {
                        for (int lx = 0; lx <= 4; lx++) {
                            rightLight[SectionInfoLayout.voxelIndex(lx, ly, 5)] = SectionInfoLayout.packLightByte(15, 0);
                        }
                    }
                    pipeline.updateSectionLight(secRight, rightLight, camSecX, camSecY, camSecZ);

                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // Layer 1a quads on secLeft (x=10..16, z=5) and secRight (x=0..6, z=5)
                        PackedAxisQuadLayout.write(qPtr, 10, 2, 4, 6, 4, 3, false, 0, matWhite, 0, secLeft, 0);
                        pipeline.uploadAxisQuads(secLeft, qPtr, 1, false, 3, false, 10f, 2f, 5f, 16f, 6f, 5f);

                        PackedAxisQuadLayout.write(qPtr, 0, 2, 4, 6, 4, 3, false, 0, matWhite, 0, secRight, 0);
                        pipeline.uploadAxisQuads(secRight, qPtr, 1, false, 3, false, 0f, 2f, 5f, 6f, 6f, 5f);

                        // Leaf at dist 21m (>= 16.0f && < 24.0f): world x in [4..10], y in [70..76], z=-1
                        int leafFlags = PackedAxisQuadLayout.packFlags(true, 0, true);
                        PackedAxisQuadLayout.write(qPtr, 4, 6, 14, 6, 6, 3, false, leafFlags, matLeaf, 0, secMidLeaf, 0);
                        pipeline.uploadAxisQuads(secMidLeaf, qPtr, 1, true, 3, true, 4f, 6f, 15f, 10f, 12f, 15f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    ByteBuffer rgbaReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        for (int f = 0; f < 3; f++) {
                            clearColorBuf.position(0).limit(4);
                            clearDepthBuf.position(0).limit(1);
                            GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                            GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                            pipeline.frameState().updateFromMatrices(16.0, 68.5, 20.0, 16.0, 68.5, 20.0, view, view, proj);
                            pipeline.frameState().setLightingAndTiming(0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, f, 0.0f, 1.0f, f);
                            pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        }
                        GL11C.glFinish();
                        pipeline.pollCounterReadback();

                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, vanillaFbo.id());
                        rgbaReadback.clear();
                        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, rgbaReadback);
                        depthReadback.clear();
                        GL11C.glReadPixels(0, 0, WIDTH, HEIGHT, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, depthReadback);
                        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);

                        // Verify 4-tap planar cross-section light interpolation at x=16.0
                        int[] pxDark = projectWorldPointToPixel(pipeline, 11.5, 68.5, 5.0);
                        int[] pxTorch = projectWorldPointToPixel(pipeline, 15.0, 68.5, 5.0);
                        int[] pxCross = projectWorldPointToPixel(pipeline, 16.0, 68.5, 5.0);
                        int[] pxSky = projectWorldPointToPixel(pipeline, 18.0, 68.5, 5.0);
                        int[] rgbDark = unpackRgb(rgbaReadback, (pxDark[1] * WIDTH + pxDark[0]) * 4);
                        int[] rgbTorch = unpackRgb(rgbaReadback, (pxTorch[1] * WIDTH + pxTorch[0]) * 4);
                        int[] rgbCross = unpackRgb(rgbaReadback, (pxCross[1] * WIDTH + pxCross[0]) * 4);
                        int[] rgbSky = unpackRgb(rgbaReadback, (pxSky[1] * WIDTH + pxSky[0]) * 4);
                        assertTrue(rgbDark[0] < 45 && rgbDark[1] < 45 && rgbDark[2] < 45,
                            "Expected dark secLeft, got " + java.util.Arrays.toString(rgbDark));
                        assertTrue(rgbTorch[0] > 180 && rgbTorch[0] > rgbTorch[2] + 20,
                            "Expected warm torchlight, got " + java.util.Arrays.toString(rgbTorch));
                        assertTrue(rgbCross[0] >= 90 && rgbCross[1] >= 90 && rgbCross[2] >= 90
                                && Math.abs(rgbCross[0] - rgbCross[2]) <= 20,
                            "Expected cross-section blend at x=16.0, got " + java.util.Arrays.toString(rgbCross));
                        assertTrue(rgbSky[0] > 180 && rgbSky[1] > 180 && rgbSky[2] > 180,
                            "Expected bright secRight sky light, got " + java.util.Arrays.toString(rgbSky));

                        // Verify leaf at 21m (>= 16.0f && < 24.0f) promoted to Pass 3a opaque with zero white holes at border
                        assertEquals(1, pipeline.lastPromotedLeafQuadCount());
                        int[] pxLeafBorder = projectWorldPointToPixel(pipeline, 4.15, 70.15, -1.0);
                        int[] rgbLeafBorder = unpackRgb(rgbaReadback, (pxLeafBorder[1] * WIDTH + pxLeafBorder[0]) * 4);
                        assertTrue(rgbLeafBorder[1] >= 110 && rgbLeafBorder[0] < 60 && rgbLeafBorder[2] < 60,
                            "Promoted 21m leaf border must render green without white holes, got "
                                + java.util.Arrays.toString(rgbLeafBorder));

                        // Verify Pass 4 sky write + Pass 6a/6b tile resolve preserve clean sky pixel & skip SUB_RES_CLEAR
                        assertSkyPixel(rgbaReadback, depthReadback, 0, HEIGHT - 1);
                        pipeline.profiler().pollAvailableResults();
                        assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_4_TILE_CLASSIFY));
                        assertFalse(pipeline.profiler().hasPassSample(MvpRenderPipeline.SUB_RES_CLEAR));
                    } finally {
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(rgbaReadback);
                        MemoryUtil.memFree(depthReadback);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void sixtyFourThreadCompactionMatchesReferenceFor1To128PrimitivesUnderBothSubgroupAndFallback() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-step3-compact64-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                GlslPreprocessor pre = new GlslPreprocessor((cur, inc) -> {
                    String path = inc.startsWith("shaders/") ? inc : "shaders/" + inc;
                    try (InputStream in = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream(path)) {
                        if (in == null) {
                            return null;
                        }
                        return new GlslPreprocessor.ResolvedInclude(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                });
                GlShaderCompiler compiler = new GlShaderCompiler(pre);
                String compactSrc;
                try (InputStream in = MvpPipelineHeadlessTest.class.getClassLoader().getResourceAsStream("shaders/cull/compact_prims.comp")) {
                    assertNotNull(in);
                    compactSrc = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }

                List<Boolean> modes = new ArrayList<>();
                modes.add(Boolean.FALSE); // Shared-memory 64-element fallback (always tested)
                if (GlShaderCompiler.SubgroupSupport.detectFromCurrentContext().isSupported()) {
                    modes.add(Boolean.TRUE); // Subgroup path when supported
                }

                int[] primCountsToTest = {1, 17, 63, 64, 65, 97, 127, 128};
                int totalPrims = 0;
                for (int pc : primCountsToTest) {
                    totalPrims += pc;
                }

                for (boolean useSubgroup : modes) {
                    int prog = compiler.compileCompute("shaders/cull/compact_prims.comp", compactSrc, Map.of(), false, useSubgroup);
                    try (
                        GlBuffer clusterMetaBuf = new GlBuffer();
                        GlBuffer visClusterBuf = new GlBuffer();
                        GlBuffer workQueueBuf = new GlBuffer();
                        GlBuffer compactedPrimBuf = new GlBuffer();
                        GlBuffer indirectCmdBuf = new GlBuffer();
                        GlBuffer indirectCntBuf = new GlBuffer()
                    ) {
                        int n = primCountsToTest.length;
                        clusterMetaBuf.allocateImmutable(
                            (long) n * org.sakus.europium.coregl.layout.ClusterMetaLayout.SIZE_BYTES,
                            org.lwjgl.opengl.GL44C.GL_DYNAMIC_STORAGE_BIT
                        );
                        visClusterBuf.allocateImmutable((long) n * 4L, org.lwjgl.opengl.GL44C.GL_DYNAMIC_STORAGE_BIT);
                        workQueueBuf.allocateImmutable((long) n * 4L, org.lwjgl.opengl.GL44C.GL_DYNAMIC_STORAGE_BIT);
                        compactedPrimBuf.allocateImmutable((long) totalPrims * 4L, org.lwjgl.opengl.GL44C.GL_DYNAMIC_STORAGE_BIT);
                        indirectCmdBuf.allocateImmutable(48L * 16L, org.lwjgl.opengl.GL44C.GL_DYNAMIC_STORAGE_BIT);
                        indirectCntBuf.allocateImmutable(128L * 4L, org.lwjgl.opengl.GL44C.GL_DYNAMIC_STORAGE_BIT);

                        ByteBuffer metaBytes = MemoryUtil.memAlloc(n * org.sakus.europium.coregl.layout.ClusterMetaLayout.SIZE_BYTES);
                        IntBuffer visData = MemoryUtil.memAllocInt(n);
                        IntBuffer wqData = MemoryUtil.memAllocInt(n);
                        IntBuffer cntData = MemoryUtil.memAllocInt(128);
                        IntBuffer cmdData = MemoryUtil.memAllocInt(48 * 4);
                        IntBuffer primReadback = MemoryUtil.memAllocInt(totalPrims);
                        try {
                            long metaAddr = MemoryUtil.memAddress(metaBytes);
                            List<GpuCompactionReference.ClusterCandidate> refCandidates = new ArrayList<>();
                            for (int i = 0; i < n; i++) {
                                int pc = primCountsToTest[i];
                                boolean cutout = (i & 1) != 0;
                                int flags = org.sakus.europium.coregl.layout.ClusterMetaLayout.FLAG_ACTIVE
                                    | (cutout ? org.sakus.europium.coregl.layout.ClusterMetaLayout.FLAG_CUTOUT : 0);
                                int layerAndFlags = org.sakus.europium.coregl.layout.ClusterMetaLayout.packLayerAndFlags(0, 0, pc, flags);
                                org.sakus.europium.coregl.layout.ClusterMetaLayout.write(
                                    metaAddr + (long) i * org.sakus.europium.coregl.layout.ClusterMetaLayout.SIZE_BYTES,
                                    layerAndFlags, 0, 1, 0, 0f, 0f, 0f, 0
                                );
                                visData.put(i, i);
                                int slot = cutout ? 16 : 2;
                                wqData.put(i, (i << 6) | ((slot & 0x1F) << 1) | (cutout ? 1 : 0));
                                refCandidates.add(new GpuCompactionReference.ClusterCandidate(
                                    i, 0, pc, cutout, cutout ? 2.0f : 10.0f, true, false
                                ));
                            }

                            int slot2Prims = 0;
                            int slot16Prims = 0;
                            for (int i = 0; i < n; i++) {
                                if ((i & 1) == 0) slot2Prims += primCountsToTest[i];
                                else slot16Prims += primCountsToTest[i];
                            }

                            for (int i = 0; i < 128; i++) cntData.put(i, 0);
                            // CNT_SLOT_RANGE_BASE = 68; Slot 2 range: [0, slot2Prims)
                            cntData.put(68 + 2 * 2, 0);
                            cntData.put(68 + 2 * 2 + 1, slot2Prims);
                            // Slot 16 range: [slot2Prims, slot2Prims + slot16Prims)
                            cntData.put(68 + 16 * 2, slot2Prims);
                            cntData.put(68 + 16 * 2 + 1, slot2Prims + slot16Prims);

                            for (int i = 0; i < 48 * 4; i++) cmdData.put(i, 0);
                            cmdData.put(2 * 4 + 1, 1);
                            cmdData.put(2 * 4 + 2, 0);
                            cmdData.put(16 * 4 + 1, 1);
                            cmdData.put(16 * 4 + 2, slot2Prims * 6);

                            GL45C.glNamedBufferSubData(clusterMetaBuf.id(), 0L, metaBytes);
                            GL45C.glNamedBufferSubData(visClusterBuf.id(), 0L, visData);
                            GL45C.glNamedBufferSubData(workQueueBuf.id(), 0L, wqData);
                            GL45C.glNamedBufferSubData(indirectCntBuf.id(), 0L, cntData);
                            GL45C.glNamedBufferSubData(indirectCmdBuf.id(), 0L, cmdData);

                            GL20C.glUseProgram(prog);
                            GL45C.glBindBufferBase(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER, 0, clusterMetaBuf.id());
                            GL45C.glBindBufferBase(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER, 1, visClusterBuf.id());
                            GL45C.glBindBufferBase(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER, 2, workQueueBuf.id());
                            GL45C.glBindBufferBase(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER, 3, compactedPrimBuf.id());
                            GL45C.glBindBufferBase(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER, 4, indirectCmdBuf.id());
                            GL45C.glBindBufferBase(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BUFFER, 5, indirectCntBuf.id());
                            GL41C.glProgramUniform1ui(prog, 0, 0);
                            org.lwjgl.opengl.GL43C.glDispatchCompute(n, 1, 1);
                            org.lwjgl.opengl.GL42C.glMemoryBarrier(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
                            GL11C.glFinish();

                            GL45C.glGetNamedBufferSubData(indirectCmdBuf.id(), 0L, cmdData);
                            GL45C.glGetNamedBufferSubData(compactedPrimBuf.id(), 0L, primReadback);

                            assertEquals(slot2Prims * 6, cmdData.get(2 * 4), "Slot 2 count mismatch for useSubgroup=" + useSubgroup);
                            assertEquals(slot16Prims * 6, cmdData.get(16 * 4), "Slot 16 count mismatch for useSubgroup=" + useSubgroup);

                            // Verify every single compacted word across <= 64 and 65..128 primitives
                            GpuCompactionReference.SimulationResult refSim =
                                GpuCompactionReference.simulateTwoPass(refCandidates, n, totalPrims);
                            assertEquals(totalPrims, refSim.compactedPrims().length);

                            int[] seenCounts = new int[n];
                            for (int p = 0; p < totalPrims; p++) {
                                int word = primReadback.get(p);
                                int visIdx = VBufferWord.unpackVisibleClusterIdx(word);
                                int localPrim = VBufferWord.unpackLocalPrimId(word);
                                boolean cutoutFlag = VBufferWord.unpackFlag(word);
                                assertTrue(visIdx >= 0 && visIdx < n);
                                assertEquals((visIdx & 1) != 0, cutoutFlag);
                                if ((visIdx & 1) == 0) {
                                    assertTrue(p < slot2Prims, "Opaque prim landed outside slot 2 range");
                                } else {
                                    assertTrue(p >= slot2Prims, "Cutout prim landed outside slot 16 range");
                                }
                                assertEquals(seenCounts[visIdx], localPrim,
                                    "Out-of-order localPrimID for cluster " + visIdx + " under useSubgroup=" + useSubgroup);
                                assertEquals(GpuCompactionReference.packVBufferWord(visIdx, localPrim, cutoutFlag), word);
                                seenCounts[visIdx]++;
                            }
                            for (int i = 0; i < n; i++) {
                                assertEquals(primCountsToTest[i], seenCounts[i]);
                            }

                            // Verify slot capacity clamping across wave boundary (cap=70 on 128-prim cluster)
                            for (int i = 0; i < 128; i++) cntData.put(i, 0);
                            cntData.put(68 + 2 * 2, 0);
                            cntData.put(68 + 2 * 2 + 1, 70);
                            for (int i = 0; i < 48 * 4; i++) cmdData.put(i, 0);
                            cmdData.put(2 * 4 + 1, 1);
                            visData.put(0, 0);
                            wqData.put(0, (0 << 6) | (2 << 1));
                            org.sakus.europium.coregl.layout.ClusterMetaLayout.write(
                                metaAddr,
                                org.sakus.europium.coregl.layout.ClusterMetaLayout.packLayerAndFlags(
                                    0, 0, 128, org.sakus.europium.coregl.layout.ClusterMetaLayout.FLAG_ACTIVE
                                ),
                                0, 1, 0, 0f, 0f, 0f, 0
                            );
                            GL45C.glNamedBufferSubData(clusterMetaBuf.id(), 0L, metaBytes);
                            GL45C.glNamedBufferSubData(visClusterBuf.id(), 0L, visData);
                            GL45C.glNamedBufferSubData(workQueueBuf.id(), 0L, wqData);
                            GL45C.glNamedBufferSubData(indirectCntBuf.id(), 0L, cntData);
                            GL45C.glNamedBufferSubData(indirectCmdBuf.id(), 0L, cmdData);
                            compactedPrimBuf.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);
                            org.lwjgl.opengl.GL43C.glDispatchCompute(1, 1, 1);
                            org.lwjgl.opengl.GL42C.glMemoryBarrier(org.lwjgl.opengl.GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
                            GL11C.glFinish();

                            GL45C.glGetNamedBufferSubData(indirectCmdBuf.id(), 0L, cmdData);
                            GL45C.glGetNamedBufferSubData(compactedPrimBuf.id(), 0L, primReadback);
                            assertEquals(70 * 6, cmdData.get(2 * 4), "Clamped count mismatch for useSubgroup=" + useSubgroup);
                            for (int p = 0; p < 70; p++) {
                                assertEquals(GpuCompactionReference.packVBufferWord(0, p, false), primReadback.get(p));
                            }
                            assertEquals(0, primReadback.get(70), "Must not write past clamped slot capacity 70");
                        } finally {
                            MemoryUtil.memFree(metaBytes);
                            MemoryUtil.memFree(visData);
                            MemoryUtil.memFree(wqData);
                            MemoryUtil.memFree(cntData);
                            MemoryUtil.memFree(cmdData);
                            MemoryUtil.memFree(primReadback);
                        }
                    } finally {
                        GL20C.glDeleteProgram(prog);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void stationaryCutoutsSkipEndHiZAndPass2bHiZGatesOnDisoccludedCandidates() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-step3-stationary-hiz-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:cutout_cyan", 0.0f, 0.5f, 0.5f, 0.5f, 0.5f
                    );

                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // Opaque red quad
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 4, 4, 3, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 6f, 8f, 5f);
                        // Cutout cyan quad in same visible section (must NOT force End-Hi-Z when stationary)
                        int cutFlags = PackedAxisQuadLayout.packFlags(true, 0, false);
                        PackedAxisQuadLayout.write(qPtr, 9, 4, 4, 4, 4, 3, false, cutFlags, matCutout, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, true, 3, false, 9f, 4f, 5f, 13f, 8f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 18.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer cntBuf = MemoryUtil.memAllocInt(18);
                    IntBuffer cmdBuf = MemoryUtil.memAllocInt(MvpRenderPipeline.INDIRECT_COMMAND_COUNT * 4);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        MvpRenderPipeline.SectionVisibilityPredicate allVisible = (sx, sy, sz) -> true;
                        for (int frame = 0; frame < 4; frame++) {
                            pipeline.updateVisibleSections(allVisible);
                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, frame, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            pipeline.pollCounterReadback();
                            cntBuf.clear();
                            GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntBuf);
                            cmdBuf.clear();
                            GL45C.glGetNamedBufferSubData(pipeline.drawIndirectBuffer().id(), 0L, cmdBuf);

                            // No disoccluded candidates -> Pass 2b Hi-Z indirect dispatches must be zeroed
                            assertEquals(0, cntBuf.get(7), "Expected 0 disoccluded candidates");
                            assertEquals(
                                0,
                                cmdBuf.get(MvpRenderPipeline.CMD_INDEX_PASS2B_HIZ_COPY * 4),
                                "Pass 2b Hi-Z copy dispatch must be 0 when candCount == 0"
                            );
                            assertEquals(
                                0,
                                cmdBuf.get(MvpRenderPipeline.CMD_INDEX_PASS2B_HIZ_SPD_BASE * 4),
                                "Pass 2b Hi-Z SPD dispatch must be 0 when candCount == 0"
                            );

                            if (frame < 2) {
                                assertEquals(0, cntBuf.get(17), "Frame " + frame + " seeds Hi-Z ping-pong pair");
                            } else {
                                assertEquals(1, cntBuf.get(17),
                                    "Stationary frame " + frame + " with cutouts must skip End-Hi-Z");
                                assertTrue(pipeline.staticFrameStreak() >= 2);
                            }
                        }
                        assertTrue(pipeline.lastEndHiZSkipped());

                        // Pan camera -> staticFrameStreak resets to 0 and End-Hi-Z rebuilds cleanly
                        pipeline.updateVisibleSections(allVisible);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX + 1.5, camY, camZ, view, proj, 4, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        pipeline.pollCounterReadback();
                        cntBuf.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntBuf);
                        assertEquals(0, pipeline.staticFrameStreak());
                        assertEquals(0, cntBuf.get(17), "Camera pan must re-enable End-Hi-Z rebuild");
                        assertFalse(pipeline.lastEndHiZSkipped());

                        int[] redPx = projectWorldPointToPixel(pipeline, 4.0, 70.0, 5.0);
                        int rIdx = (redPx[1] * WIDTH + redPx[0]) * 4;
                        assertTrue((colorReadback.get(rIdx) & 0xFF) >= 160);

                        int[] cutPx = projectWorldPointToPixel(pipeline, 11.0, 70.0, 5.0);
                        int cIdx = (cutPx[1] * WIDTH + cutPx[0]) * 4;
                        assertTrue((colorReadback.get(cIdx + 2) & 0xFF) >= 160);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(cntBuf);
                        MemoryUtil.memFree(cmdBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void opaqueClusterBehindCutoutDoesNotPingPongHiZWhenStationary() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-opaque-behind-cutout-hiz-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red_back", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:cutout_cyan_front", 0.0f, 0.5f, 0.5f, 0.5f, 0.5f
                    );

                    int secFront = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    int secBack = pipeline.sectionTable().loadSection(
                        0, 4, -1, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // Front cutout quad at world z=8 in secFront (0, 64, 0)
                        int cutFlags = PackedAxisQuadLayout.packFlags(true, 0, false);
                        PackedAxisQuadLayout.write(qPtr, 4, 2, 7, 8, 8, 3, false, cutFlags, matCutout, 0, secFront, 0);
                        pipeline.uploadAxisQuads(secFront, qPtr, 1, true, 3, false, 4f, 2f, 8f, 12f, 10f, 8f);

                        // Opaque red quad strictly behind cutout at world z=12 in secBack (0, 64, -16) -> world z = -4
                        PackedAxisQuadLayout.write(qPtr, 4, 2, 11, 8, 8, 3, false, 0, matRed, 0, secBack, 0);
                        pipeline.uploadAxisQuads(secBack, qPtr, 1, false, 3, false, 4f, 2f, 12f, 12f, 10f, 12f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 18.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer cntBuf = MemoryUtil.memAllocInt(18);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        MvpRenderPipeline.SectionVisibilityPredicate allVisible = (sx, sy, sz) -> true;
                        for (int frame = 0; frame < 4; frame++) {
                            pipeline.updateVisibleSections(allVisible);
                            renderAndReadCenter(
                                pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, frame, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            pipeline.pollCounterReadback();
                            cntBuf.clear();
                            GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntBuf);

                            assertEquals(0, cntBuf.get(7), "Cutout must not occlude opaque cluster in End-Hi-Z (frame " + frame + ")");
                            assertEquals(0, cntBuf.get(16), "Pass 2b opaque prims must stay 0 (frame " + frame + ")");
                        }
                        assertTrue(pipeline.lastEndHiZSkipped());

                        // Center sees opaque cyan cutout texel (fractional tile UV 0.5, 0.5)
                        int[] centerPx = projectWorldPointToPixel(pipeline, 8.5, 70.5, 8.0);
                        int centerIdx = (centerPx[1] * WIDTH + centerPx[0]) * 4;
                        assertTrue(
                            (colorReadback.get(centerIdx) & 0xFF) < 60
                                && (colorReadback.get(centerIdx + 1) & 0xFF) >= 150
                                && (colorReadback.get(centerIdx + 2) & 0xFF) >= 180,
                            "Expected cyan cutout center pixel, got RGB=("
                                + (colorReadback.get(centerIdx) & 0xFF) + ","
                                + (colorReadback.get(centerIdx + 1) & 0xFF) + ","
                                + (colorReadback.get(centerIdx + 2) & 0xFF) + ")"
                        );

                        // Ray through (7.1, 69.1, 8.0) hits cutout alpha=0 hole (fract 0.1,0.1) and continues to red quad at z=-4
                        int[] borderBehindPx = projectWorldPointToPixel(pipeline, 7.1, 69.1, 8.0);
                        int borderIdx = (borderBehindPx[1] * WIDTH + borderBehindPx[0]) * 4;
                        assertTrue(
                            (colorReadback.get(borderIdx) & 0xFF) >= 160
                                && (colorReadback.get(borderIdx + 1) & 0xFF) < 60
                                && (colorReadback.get(borderIdx + 2) & 0xFF) < 60,
                            "Expected red opaque quad visible through cutout border hole, got RGB=("
                                + (colorReadback.get(borderIdx) & 0xFF) + ","
                                + (colorReadback.get(borderIdx + 1) & 0xFF) + ","
                                + (colorReadback.get(borderIdx + 2) & 0xFF) + ")"
                        );

                        // Pan camera -> re-enables End-Hi-Z rebuild cleanly
                        pipeline.updateVisibleSections(allVisible);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX + 1.0, camY, camZ, view, proj, 4, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        pipeline.pollCounterReadback();
                        assertFalse(pipeline.lastEndHiZSkipped());
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(cntBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void directSingleBucket2dResolveSkipsPass4AndSwitchesBackToMultiBucketOnMixedMaterials() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-direct-single-bucket-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);
                    pipeline.setFusedResolveEnabled(false);

                    TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                    int layerRed = buckets.allocateLayers(0, 1);
                    int layerCut = buckets.allocateLayers(0, 1);
                    ByteBuffer redBuf = makeSolidRgba(16, 16, 220, 40, 40, 255);
                    ByteBuffer cutBuf = makeCutoutBorderRgba(16, 16, 40, 200, 240);
                    try {
                        buckets.uploadLayerRgba8(0, layerRed, redBuf, true);
                        buckets.uploadLayerRgba8(0, layerCut, cutBuf, true);
                    } finally {
                        MemoryUtil.memFree(redBuf);
                        MemoryUtil.memFree(cutBuf);
                    }

                    int matRed = pipeline.materialRegistry().registerOrUpdate(
                        "test:b0_red", 0, layerRed, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.0f, 0xFFFF_FFFF, 0f, 0f, 1f, 1f
                    );
                    int matCut = pipeline.materialRegistry().registerOrUpdate(
                        "test:b0_cut", 0, layerCut, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.5f, 0xFFFF_FFFF, 0f, 0f, 1f, 1f
                    );

                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    long axPtr = MemoryUtil.nmemAlloc(2L * PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(axPtr, 2, 4, 4, 4, 4, 3, false, 0, matRed, 0, secId, 0);
                        PackedAxisQuadLayout.write(
                            axPtr + PackedAxisQuadLayout.SIZE_BYTES,
                            10, 4, 4, 4, 4, 3, false, PackedAxisQuadLayout.packFlags(true, 0, false), matCut, 0, secId, 0
                        );
                        pipeline.uploadAxisQuads(secId, axPtr, 1, false, 3, false, 2f, 4f, 5f, 6f, 8f, 5f);
                        pipeline.uploadAxisQuads(secId, axPtr + PackedAxisQuadLayout.SIZE_BYTES, 1, true, 3, false, 10f, 4f, 5f, 14f, 8f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(axPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 16.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer tileIndirectCmds = MemoryUtil.memAllocInt(6 * 4);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Frame 0: Sole Bucket 0 -> direct 2D resolve active, Pass 4 skipped (tileDispatchIndirect == 0)
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        assertEquals(0, pipeline.activeDirectSingleBucket());
                        tileIndirectCmds.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.tileDispatchIndirectBuffer().id(), 0L, tileIndirectCmds);
                        assertEquals(0, tileIndirectCmds.get(0), "Pass 4 must be skipped in direct single-bucket mode");
                        assertEquals(0, tileIndirectCmds.get(5 * 4));
                        assertSkyPixel(colorReadback, depthReadback, 2, HEIGHT - 2);

                        int[] redPx = projectWorldPointToPixel(pipeline, 4.0, 70.0, 5.0);
                        int rIdx = (redPx[1] * WIDTH + redPx[0]) * 4;
                        assertTrue((colorReadback.get(rIdx) & 0xFF) >= 160 && (colorReadback.get(rIdx + 2) & 0xFF) < 60);

                        int[] cutPx = projectWorldPointToPixel(pipeline, 12.5, 70.5, 5.0);
                        int cIdx = (cutPx[1] * WIDTH + cutPx[0]) * 4;
                        assertTrue((colorReadback.get(cIdx + 2) & 0xFF) >= 160 && (colorReadback.get(cIdx) & 0xFF) < 60);

                        // Add a Bucket 2 material -> dynamically disables direct single-bucket & enables Pass 4 + 6a/6b!
                        int layerB2 = buckets.allocateLayers(2, 1);
                        ByteBuffer green64 = makeSolidRgba(64, 64, 30, 220, 30, 255);
                        try {
                            buckets.uploadLayerRgba8(2, layerB2, green64, true);
                        } finally {
                            MemoryUtil.memFree(green64);
                        }
                        int matGreenB2 = pipeline.materialRegistry().registerOrUpdate(
                            "test:b2_green", 2, layerB2, 1, 0.0f,
                            MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                            0.0f, 0xFFFF_FFFF, 0f, 0f, 1f, 1f
                        );
                        long axB2Ptr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                        try {
                            PackedAxisQuadLayout.write(axB2Ptr, 6, 4, 4, 3, 4, 3, false, 0, matGreenB2, 0, secId, 0);
                            pipeline.uploadAxisQuads(secId, axB2Ptr, 1, false, 3, false, 6f, 4f, 5f, 9f, 8f, 5f);
                        } finally {
                            MemoryUtil.nmemFree(axB2Ptr);
                        }

                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        assertEquals(-1, pipeline.activeDirectSingleBucket());
                        tileIndirectCmds.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.tileDispatchIndirectBuffer().id(), 0L, tileIndirectCmds);
                        assertTrue(tileIndirectCmds.get(0) > 0, "Expected Bucket 0 tile list populated via Pass 4");
                        assertTrue(tileIndirectCmds.get(2 * 4) > 0, "Expected Bucket 2 tile list populated via Pass 4");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(tileIndirectCmds);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void cutoutFrontToBackBandsAndLayer1aCullVsLayer1bDoubleSided() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-cutout-cull-bands-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setProfilingEnabled(true);

                    int matCutout = pipeline.materialRegistry().registerAtlasSprite(
                        "test:cutout_cyan", 0.0f, 0.5f, 0.5f, 0.5f, 0.5f
                    );
                    int secNear = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    int secFar = pipeline.sectionTable().loadSection(
                        0, 4, -3, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );

                    long axPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long subPtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        // Near L1a cutout front-facing (+Z, band 0 at dist=5m)
                        int cutFlags = PackedAxisQuadLayout.packFlags(true, 0, false);
                        PackedAxisQuadLayout.write(axPtr, 2, 4, 9, 3, 4, 3, false, cutFlags, matCutout, 0, secNear, 0);
                        pipeline.uploadAxisQuads(secNear, axPtr, 1, true, -1, false, 2f, 4f, 10f, 5f, 8f, 10f);

                        // Far L1a cutout back-facing (-Z, band 2 at dist=58m): Pass 3b HW CullFace must cull it
                        PackedAxisQuadLayout.write(axPtr, 10, 4, 0, 4, 4, 2, false, cutFlags, matCutout, 0, secFar, 0);
                        pipeline.uploadAxisQuads(secFar, axPtr, 1, true, -1, false, 10f, 4f, 0f, 14f, 8f, 0f);

                        // Near L1b SubVoxelQuad back-facing (-Z winding) must stay visible (setCullFace(false))
                        SubVoxelQuadLayout.write(
                            subPtr,
                            9.0f, 5.0f, 10.0f,
                            -3.0f, 0.0f, 0.0f,
                            0.0f, 3.0f, 0.0f,
                            matCutout,
                            0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f,
                            0, secNear, SubVoxelQuadLayout.FLAG_CUTOUT
                        );
                        pipeline.uploadSubVoxelQuads(secNear, subPtr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(axPtr);
                        MemoryUtil.nmemFree(subPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 15.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    IntBuffer cntBuf = MemoryUtil.memAllocInt(120);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();

                        cntBuf.clear();
                        GL45C.glGetNamedBufferSubData(pipeline.indirectCountBuffer().id(), 0L, cntBuf);
                        // L1a has 2 distinct cutout distance bands (band 0 + band 2), L1b has 1 band -> total = 3 draws
                        assertEquals(2, cntBuf.get(116), "Expected 2 Front-to-Back L1a cutout draws");
                        assertEquals(1, cntBuf.get(117), "Expected 1 L1b cutout draw");
                        assertEquals(3, cntBuf.get(1), "Total cutout2aDraws must equal 1a + 1b = 3");

                        // 1. Front-facing L1a cutout renders cyan center
                        int[] nearAxPx = projectWorldPointToPixel(pipeline, 3.5, 70.5, 10.0);
                        int nIdx = (nearAxPx[1] * WIDTH + nearAxPx[0]) * 4;
                        assertTrue((colorReadback.get(nIdx + 2) & 0xFF) >= 160 && (colorReadback.get(nIdx) & 0xFF) < 60,
                            "Front-facing L1a cutout must render cyan");

                        // 2. Back-facing L1b SubVoxelQuad (facing away, x in [6..9]) still renders cyan (double-sided!)
                        int[] subBackPx = projectWorldPointToPixel(pipeline, 7.5, 70.5, 10.0);
                        int sIdx = (subBackPx[1] * WIDTH + subBackPx[0]) * 4;
                        assertTrue((colorReadback.get(sIdx + 2) & 0xFF) >= 160 && (colorReadback.get(sIdx) & 0xFF) < 60,
                            "Back-facing L1b cutout must stay double-sided");

                        // 3. Back-facing L1a PackedAxisQuad at (12.0, 70.0, -48.0) is HW culled -> sky visible!
                        int[] backAxPx = projectWorldPointToPixel(pipeline, 12.0, 70.0, -48.0);
                        assertSkyPixel(colorReadback, depthReadback, backAxPx[0], backAxPx[1]);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(cntBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void debugGroupsTransientInvalidationAndShaderCacheColdWarmReloadWorkEndToEnd(@TempDir Path tempDir) throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-modern-gl-cache-and-invalidation-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                Path cacheDir = tempDir.resolve("shader-cache");
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    SectionTableManager.DEFAULT_MAX_SECTIONS,
                    MaterialAtlasRegistry.DEFAULT_CAPACITY,
                    65_536,
                    65_536,
                    16_384,
                    8L * 1024L * 1024L,
                    cacheDir,
                    true
                );

                byte[] firstRgb = new byte[3];
                byte[] secondRgb = new byte[3];
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer()
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);

                    double camX = 8.0, camY = 70.0, camZ = 18.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        // Cold run: populates disk cache + exercises debug groups + transient invalidation
                        try (MvpRenderPipeline coldPipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)) {
                            coldPipeline.setDebugGroupsEnabled(true);
                            int matRed = coldPipeline.materialRegistry().registerAtlasSprite(
                                "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                            );
                            int secId = coldPipeline.sectionTable().loadSection(
                                0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                            );
                            long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                            try {
                                PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                                coldPipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                            } finally {
                                MemoryUtil.nmemFree(qPtr);
                            }

                            renderAndReadCenter(
                                coldPipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            GL11C.glFinish();

                            assertTrue(
                                coldPipeline.resourcePool().invalidatedTextureCount() >= 3L,
                                "Expected >= 3 transient texture invalidations per frame"
                            );
                            int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                            firstRgb[0] = colorReadback.get(cx);
                            firstRgb[1] = colorReadback.get(cx + 1);
                            firstRgb[2] = colorReadback.get(cx + 2);
                            assertTrue((firstRgb[0] & 0xFF) > 150, "Expected opaque red pixel on cold pipeline");
                        }

                        int numFormats = GL11C.glGetInteger(GL41C.GL_NUM_PROGRAM_BINARY_FORMATS);
                        if (numFormats > 0) {
                            try (var stream = Files.list(cacheDir)) {
                                long glbinCount = stream.filter(p -> p.getFileName().toString().endsWith(".glbin")).count();
                                assertTrue(glbinCount >= 10, "Expected >= 10 cached .glbin program binaries, got " + glbinCount);
                            }
                        }

                        // Warm run: reloads programs from ProgramBinaryCache and produces identical pixels
                        try (MvpRenderPipeline warmPipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)) {
                            warmPipeline.setDebugGroupsEnabled(true);
                            int matRed = warmPipeline.materialRegistry().registerAtlasSprite(
                                "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                            );
                            int secId = warmPipeline.sectionTable().loadSection(
                                0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                            );
                            long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                            try {
                                PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                                warmPipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                            } finally {
                                MemoryUtil.nmemFree(qPtr);
                            }

                            renderAndReadCenter(
                                warmPipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                            );
                            GL11C.glFinish();

                            int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                            secondRgb[0] = colorReadback.get(cx);
                            secondRgb[1] = colorReadback.get(cx + 1);
                            secondRgb[2] = colorReadback.get(cx + 2);
                            assertArrayEquals(firstRgb, secondRgb, "Warm cached pipeline must render identical pixels");
                        }
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void allTenBuiltinOssShaderPacksCompileAndRenderCleanlyOnGl46(@TempDir Path tempDir) throws Exception {
        assertEquals(10, ShaderPackLoader.BUILTIN_OSS_PACK_IDS.size());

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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-oss10-shaderpacks-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                Path cacheDir = tempDir.resolve("pack-shader-cache");
                double camX = 8.0, camY = 70.0, camZ = 18.0;
                float[] view = new float[16];
                float[] proj = new float[16];
                CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                    (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                );

                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer()
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        byte[] vanillaaRgb = null;
                        byte[] ctrvcrRgb = null;
                        for (String packId : ShaderPackLoader.BUILTIN_OSS_PACK_IDS) {
                            LoadedShaderPack pack = ShaderPackLoader.loadFromClasspath(
                                packId,
                                MvpPipelineHeadlessTest.class.getClassLoader()
                            );
                            assertNotNull(pack, "Missing classpath shaderpack: " + packId);
                            MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults()
                                .withShaderPack(pack);
                            MvpRenderPipeline.Config cachedCfg = new MvpRenderPipeline.Config(
                                cfg.maxSections(),
                                cfg.maxMaterials(),
                                cfg.maxAxisQuads(),
                                cfg.maxSubVoxelQuads(),
                                cfg.maxClusters(),
                                cfg.stagingSlotBytes(),
                                cacheDir,
                                true
                            ).withShaderPack(pack);

                            try (MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cachedCfg)) {
                                assertEquals(packId, pipeline.activeShaderPack().manifest().id());
                                int matRed = pipeline.materialRegistry().registerAtlasSprite(
                                    "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                                );
                                int secId = pipeline.sectionTable().loadSection(
                                    0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 4)
                                );
                                long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                                try {
                                    PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                                    pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                                } finally {
                                    MemoryUtil.nmemFree(qPtr);
                                }

                                renderAndReadCenter(
                                    pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                    camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                                );
                                GL11C.glFinish();

                                int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                                int r = colorReadback.get(cx) & 0xFF;
                                int g = colorReadback.get(cx + 1) & 0xFF;
                                int b = colorReadback.get(cx + 2) & 0xFF;
                                assertTrue(r > 80 && r > b, "Pack " + packId + " should render shaded red quad, got rgb=(" + r + "," + g + "," + b + ")");
                                if ("vanillaa".equals(packId)) {
                                    vanillaaRgb = new byte[]{(byte) r, (byte) g, (byte) b};
                                } else if ("ctrvcr".equals(packId)) {
                                    ctrvcrRgb = new byte[]{(byte) r, (byte) g, (byte) b};
                                }
                            }
                        }
                        assertNotNull(vanillaaRgb);
                        assertNotNull(ctrvcrRgb);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void localComplementaryShaderPacksRenderCleanlyWhenPresent() throws Exception {
        Path reimDir = Path.of("../mc-bridge/fabric/run/shaderpacks/complementary-reimagined");
        if (!Files.isDirectory(reimDir)) {
            reimDir = Path.of("mc-bridge/fabric/run/shaderpacks/complementary-reimagined");
        }
        Path unbDir = reimDir.getParent().resolve("complementary-unbound");
        Assumptions.assumeTrue(
            Files.isDirectory(reimDir) && Files.isDirectory(unbDir),
            "Local-only Complementary ports not present on this machine"
        );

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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-local-complementary-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                double camX = 8.0, camY = 70.0, camZ = 18.0;
                float[] view = new float[16];
                float[] proj = new float[16];
                CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                    (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                );

                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer()
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        for (Path packDir : List.of(reimDir, unbDir)) {
                            LoadedShaderPack pack = ShaderPackLoader.loadFromDirectory(packDir);
                            MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults().withShaderPack(pack);
                            try (MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)) {
                                int matRed = pipeline.materialRegistry().registerAtlasSprite(
                                    "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                                );
                                int secId = pipeline.sectionTable().loadSection(
                                    0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 4)
                                );
                                long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                                try {
                                    PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                                    pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                                } finally {
                                    MemoryUtil.nmemFree(qPtr);
                                }
                                renderAndReadCenter(
                                    pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                                    camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                                );
                                GL11C.glFinish();

                                int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                                int r = colorReadback.get(cx) & 0xFF;
                                int b = colorReadback.get(cx + 2) & 0xFF;
                                assertTrue(r > 80 && r > b, "Complementary pack " + pack.manifest().id() + " must render shaded red quad");
                            }
                        }
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void reloadShaderPackHotSwapsProgramsWithoutLosingGeometry(@TempDir Path tempDir) throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-hot-reload-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                double camX = 8.0, camY = 70.0, camZ = 18.0;
                float[] view = new float[16];
                float[] proj = new float[16];
                CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                    (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                );

                Path cacheDir = tempDir.resolve("hot-reload-cache");
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 256, 256, 64, 64L * 1024L, cacheDir, true
                );

                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 4)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();
                        int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] defaultRgb = unpackRgb(colorReadback, cx);
                        assertTrue(defaultRgb[0] > 80 && defaultRgb[0] > defaultRgb[2]);

                        ClassLoader cl = MvpPipelineHeadlessTest.class.getClassLoader();
                        LoadedShaderPack makeup = ShaderPackLoader.loadFromClasspath("makeup-ultra-fast", cl);
                        LoadedShaderPack vanillaa = ShaderPackLoader.loadFromClasspath("vanillaa", cl);
                        assertNotNull(makeup);
                        assertNotNull(vanillaa);

                        pipeline.reloadShaderPack(makeup);
                        assertEquals("makeup-ultra-fast", pipeline.activeShaderPack().manifest().id());
                        assertEquals(1, pipeline.sectionTable().loadedSectionCount());
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();
                        int[] makeupRgb = unpackRgb(colorReadback, cx);
                        assertTrue(makeupRgb[0] > 80 && makeupRgb[0] > makeupRgb[2]);

                        pipeline.reloadShaderPack(vanillaa);
                        assertEquals("vanillaa", pipeline.activeShaderPack().manifest().id());
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 2, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();
                        int[] vanillaaRgb = unpackRgb(colorReadback, cx);
                        assertTrue(vanillaaRgb[0] > 80 && vanillaaRgb[0] > vanillaaRgb[2]);

                        pipeline.reloadShaderPack(null);
                        assertNull(pipeline.activeShaderPack());
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 3, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();
                        int[] restoredRgb = unpackRgb(colorReadback, cx);
                        assertEquals(defaultRgb[0], restoredRgb[0]);
                        assertEquals(defaultRgb[1], restoredRgb[1]);
                        assertEquals(defaultRgb[2], restoredRgb[2]);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors during shaderpack hot-reload, got: "
                        + debugMessenger.recentMessages());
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
    void europiumLumenPhotorealPipelineRendersCleanlyOnGl46(@TempDir Path tempDir) throws Exception {
        assertTrue(ShaderPackLoader.BUILTIN_ORIGINAL_PACK_IDS.contains("europium-lumen"));
        ClassLoader cl = MvpPipelineHeadlessTest.class.getClassLoader();
        LoadedShaderPack lumenPack = ShaderPackLoader.loadFromClasspath("europium-lumen", cl);
        assertNotNull(lumenPack, "Missing classpath shaderpack: europium-lumen");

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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "europium-lumen-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                Path cacheDir = tempDir.resolve("lumen-shader-cache");
                double camX = 8.0, camY = 70.0, camZ = 18.0;
                float[] view = new float[16];
                float[] proj = new float[16];
                CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                    (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                );

                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    GlTexture2D benchColorTex = new GlTexture2D();
                    GlTexture2D benchDepthTex = new GlTexture2D();
                    GlFramebuffer benchFbo = new GlFramebuffer()
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    final int benchW = 1920;
                    final int benchH = 1181;
                    benchColorTex.allocateImmutable(1, GL11C.GL_RGBA8, benchW, benchH);
                    benchColorTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    benchColorTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    benchDepthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, benchW, benchH);
                    benchDepthTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    benchDepthTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    benchFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, benchColorTex, 0);
                    benchFbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, benchDepthTex, 0);
                    benchFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    benchFbo.assertComplete();

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        MvpRenderPipeline.Config base = MvpRenderPipeline.Config.defaults();
                        MvpRenderPipeline.Config lumenCfg = new MvpRenderPipeline.Config(
                            base.maxSections(),
                            base.maxMaterials(),
                            base.maxAxisQuads(),
                            base.maxSubVoxelQuads(),
                            base.maxClusters(),
                            base.stagingSlotBytes(),
                            cacheDir,
                            true
                        ).withShaderPack(lumenPack);

                        try (MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, lumenCfg)) {
                            assertTrue(pipeline.isLumenPhotorealActive());
                            pipeline.setHybridShadowsEnabled(true);
                            pipeline.setAtmosphereCloudsEnabled(true);
                            pipeline.setClusteredLightsEnabled(true);
                            pipeline.setTranslucentPassEnabled(true);
                            pipeline.setMotionVrsEnabled(true);
                            pipeline.setTaauDrsEnabled(true);
                            pipeline.setProfilingEnabled(true);

                            int matRed = pipeline.materialRegistry().registerAtlasSprite(
                                "test:opaque_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                            );
                            int secId = pipeline.sectionTable().loadSection(
                                0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 2)
                            );

                            long solidMaskPtr = MemoryUtil.nmemCalloc(1L, VoxelSectionMaskLayout.SIZE_BYTES);
                            long approxMaskPtr = MemoryUtil.nmemCalloc(1L, VoxelSectionMaskLayout.SIZE_BYTES);
                            long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                            try {
                                for (int bz = 6; bz <= 9; bz++) {
                                    for (int by = 8; by <= 10; by++) {
                                        VoxelSectionMaskLayout.setVoxel(solidMaskPtr, 10, by, bz, true);
                                        VoxelSectionMaskLayout.setVoxel(approxMaskPtr, 10, by, bz, true);
                                    }
                                }
                                pipeline.uploadSectionVoxelMasks(secId, solidMaskPtr, approxMaskPtr);
                                PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                                pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                            } finally {
                                MemoryUtil.nmemFree(solidMaskPtr);
                                MemoryUtil.nmemFree(approxMaskPtr);
                                MemoryUtil.nmemFree(qPtr);
                            }

                            for (int f = 0; f < 5; f++) {
                                clearColorBuf.position(0).limit(4);
                                clearDepthBuf.position(0).limit(1);
                                GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                                GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                                pipeline.frameState().updateFromMatrices(camX, camY, camZ, camX, camY, camZ, view, view, proj);
                                pipeline.frameState().setLightingAndTiming(
                                    0.35f, 0.78f, 0.52f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 6000 + f, 0.0f, 1.0f, f
                                );
                                pipeline.environmentState().setSkyAndWeather(0.45f, 0.65f, 0.95f, 0.0f, 0.65f, 0.78f, 0.96f, 0.0f, 0.0f);
                                pipeline.environmentState().setCelestialAndDimension(1.0f, 0.95f, 0.88f, 0.25f, -0.35f, -0.78f, -0.52f, 0.0f, 0.0f);
                                pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                            }
                            GL11C.glFinish();

                            colorReadback.clear();
                            GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback);
                            int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                            int r = colorReadback.get(cx) & 0xFF;
                            int g = colorReadback.get(cx + 1) & 0xFF;
                            int b = colorReadback.get(cx + 2) & 0xFF;
                            assertTrue(r > 80 && r > b, "europium-lumen should render bright sunlit red quad, got rgb=(" + r + "," + g + "," + b + ")");

                            // Check upper sky pixel (top-left in OpenGL bottom-up coordinates) has physical Rayleigh blue sky
                            int topSkyIdx = ((HEIGHT - 2) * WIDTH + 2) * 4;
                            int skyR = colorReadback.get(topSkyIdx) & 0xFF;
                            int skyG = colorReadback.get(topSkyIdx + 1) & 0xFF;
                            int skyB = colorReadback.get(topSkyIdx + 2) & 0xFF;
                            System.out.printf("LUMEN sample quadRgb=(%d,%d,%d) topSkyRgb=(%d,%d,%d)%n", r, g, b, skyR, skyG, skyB);
                            assertTrue(skyB > skyR + 15 && skyB > 45, "Physical upper sky must be vividly blue, got rgb=(" + skyR + "," + skyG + "," + skyB + ")");

                            // 1920x1181 GPU timing probe on current hardware
                            float[] benchProj = new float[16];
                            CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                                (float) Math.toRadians(70.0), (float) benchW / (float) benchH, 0.05f, 512.0f, benchProj
                            );
                            for (int f = 0; f < 10; f++) {
                                clearColorBuf.position(0).limit(4);
                                clearDepthBuf.position(0).limit(1);
                                GL45C.glClearNamedFramebufferfv(benchFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                                GL45C.glClearNamedFramebufferfv(benchFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                                pipeline.frameState().updateFromMatrices(camX, camY, camZ, camX, camY, camZ, view, view, benchProj);
                                pipeline.frameState().setLightingAndTiming(
                                    0.35f, 0.78f, 0.52f, 1.0f, 0.0f, 0.0f, benchW, benchH, 6010 + f, 0.0f, 1.0f, 10 + f
                                );
                                pipeline.renderFrame(benchFbo.id(), benchW, benchH, blockAtlas.id());
                                pipeline.profiler().pollAvailableResults();
                            }
                            GL11C.glFinish();
                            pipeline.profiler().pollAvailableResults();
                            double totalGpuMs = pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_5A_HYBRID_SHADOW)
                                + pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_5C_LUMEN_GI)
                                + pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_6A_RESOLVE)
                                + pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_7_PHASE5_ATMOS_CLIPMAP)
                                + pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_8B_LUMEN_FROXEL)
                                + pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_9A_PHASE5_TAAU_BLOOM)
                                + pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_9_COMPOSITE);
                            System.out.printf(
                                "LUMEN 1920x1181 GPU profile (ms): p5a_shadow=%.3f p5c_gi=%.3f p6a_res=%.3f p7_sky_cloud=%.3f p8b_froxel=%.3f p9a_taau_bloom=%.3f p9_comp=%.3f total_lumen=%.3f%n",
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_5A_HYBRID_SHADOW),
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_5C_LUMEN_GI),
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_6A_RESOLVE),
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_7_PHASE5_ATMOS_CLIPMAP),
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_8B_LUMEN_FROXEL),
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_9A_PHASE5_TAAU_BLOOM),
                                pipeline.profiler().getLastPassTimeMs(MvpRenderPipeline.PASS_9_COMPOSITE),
                                totalGpuMs
                            );

                            // Hot-reload back to default safely
                            pipeline.reloadShaderPack(null);
                            assertFalse(pipeline.isLumenPhotorealActive());
                        }
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors on europium-lumen, got: " + debugMessenger.recentMessages());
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
    void fusedDirectResolveMatchesSplitComputeResolveOutput() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-fused-resolve-parity-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = new MvpRenderPipeline.Config(
                    64, 64, 1024, 1024, 256, 512L * 1024L, null, true, 64L * 1024L, 16
                );
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    assertTrue(pipeline.isFusedResolveEnabled());
                    assertTrue(pipeline.isFusedResolveActive());

                    TextureArrayBucketManager buckets = pipeline.textureArrayManager();
                    int layerWall = buckets.allocateLayers(0, 1);
                    int layerCut = buckets.allocateLayers(2, 1);
                    ByteBuffer wallImg = makeSolidRgba(16, 16, 210, 160, 110, 255);
                    ByteBuffer cutImg = makeCutoutBorderRgba(64, 64, 40, 210, 90);
                    try {
                        buckets.uploadLayerRgba8(0, layerWall, wallImg, true);
                        buckets.uploadLayerRgba8(2, layerCut, cutImg, true);
                    } finally {
                        MemoryUtil.memFree(wallImg);
                        MemoryUtil.memFree(cutImg);
                    }
                    int matWall = pipeline.materialRegistry().registerOrUpdate(
                        "test:fused_wall", 0, layerWall, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED,
                        0.0f, 0xFFFF_FFFF, 0f, 0f, 1f, 1f
                    );
                    int matCut = pipeline.materialRegistry().registerOrUpdate(
                        "test:fused_cut", 2, layerCut, 1, 0.0f,
                        MaterialEntryLayout.PBR_FLAG_ARRAY_BACKED
                            | (buckets.isBucketCompressed(2) ? MaterialEntryLayout.PBR_FLAG_BC7 : 0),
                        0.5f, 0xFFFF_FFFF, 0f, 0f, 1f, 1f
                    );

                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(13, 6)
                    );
                    long axPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long subPtr = MemoryUtil.nmemAlloc(SubVoxelQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(
                            axPtr, 2, 2, 4, 8, 6, 3, false,
                            PackedAxisQuadLayout.packFlags(false, 1, false), matWall, 0, secId, 0
                        );
                        pipeline.uploadAxisQuads(secId, axPtr, 1, false, 3, false, 2f, 2f, 5f, 10f, 8f, 5f);

                        SubVoxelQuadLayout.write(
                            subPtr,
                            11.0f, 2.0f, 5.0f,
                            4.0f, 0.0f, 0.0f,
                            0.0f, 4.0f, 0.0f,
                            matCut,
                            0f, 0f, 1f, 0f, 0f, 1f,
                            2, secId, SubVoxelQuadLayout.FLAG_CUTOUT
                        );
                        pipeline.uploadSubVoxelQuads(secId, subPtr, 1, true);
                    } finally {
                        MemoryUtil.nmemFree(axPtr);
                        MemoryUtil.nmemFree(subPtr);
                    }

                    double camX = 8.0, camY = 69.0, camZ = 16.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer fusedRgba = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer fusedDepth = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    ByteBuffer splitRgba = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer splitDepth = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        pipeline.setFusedResolveEnabled(true);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, fusedRgba, fusedDepth
                        );
                        GL11C.glFinish();

                        pipeline.setFusedResolveEnabled(false);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, splitRgba, splitDepth
                        );
                        GL11C.glFinish();

                        int maxChannelDiff = 0;
                        float maxDepthDiff = 0.0f;
                        int nonSkyPixels = 0;
                        for (int i = 0; i < WIDTH * HEIGHT; i++) {
                            float dF = fusedDepth.get(i);
                            float dS = splitDepth.get(i);
                            float dDiff = Math.abs(dF - dS);
                            if (dDiff > maxDepthDiff) {
                                maxDepthDiff = dDiff;
                            }
                            if (dF < 0.9999f) {
                                nonSkyPixels++;
                            }
                            int base = i * 4;
                            for (int c = 0; c < 3; c++) {
                                int diff = Math.abs((fusedRgba.get(base + c) & 0xFF) - (splitRgba.get(base + c) & 0xFF));
                                if (diff > maxChannelDiff) {
                                    maxChannelDiff = diff;
                                }
                            }
                        }
                        assertTrue(nonSkyPixels > 50, "Expected non-sky terrain pixels rendered");
                        assertTrue(maxChannelDiff <= 2,
                            "Fused vs Split RGBA max channel diff expected <= 2 (R11G11B10F quantization), got " + maxChannelDiff);
                        assertTrue(maxDepthDiff < 1e-5f,
                            "Fused vs Split depth max diff expected < 1e-5, got " + maxDepthDiff);
                        assertSkyPixel(fusedRgba, fusedDepth, 2, HEIGHT - 2);
                    } finally {
                        MemoryUtil.memFree(fusedRgba);
                        MemoryUtil.memFree(fusedDepth);
                        MemoryUtil.memFree(splitRgba);
                        MemoryUtil.memFree(splitDepth);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors in fused resolve parity test, got: "
                        + debugMessenger.recentMessages());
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
    void fusedDirectResolveWorksWithSurfaceOnlyShaderPack(@TempDir Path tempDir) throws Exception {
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();
        boolean glfwInit = GLFW.glfwInit();
        Assumptions.assumeTrue(glfwInit, "GLFW failed to initialize in this environment");

        Path packDir = tempDir.resolve("surface-only-pack");
        Files.createDirectories(packDir.resolve("shaders"));
        Files.writeString(packDir.resolve("pipeline.json"), """
            {
              "schemaVersion": 1,
              "id": "surface-only-pack",
              "name": "Surface Only Test Pack",
              "version": "1.0.0",
              "author": "Test",
              "license": "MIT",
              "surfaceShader": "shaders/surface_shade.glsl",
              "hdrOutput": false
            }
            """);
        Files.writeString(packDir.resolve("shaders/surface_shade.glsl"), """
            vec3 irisPackShadeSurface(
                vec3 albedoSrgb, vec3 normal, vec3 camRelPos, vec3 worldPos, vec2 light01,
                bool emissive, bool noShade, bool isCutout, float skyBrightness, vec3 sunDir
            ) {
                return albedoSrgb * vec3(0.35, 0.55, 1.0);
            }
            """);

        long window = 0L;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE);

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-fused-surface-pack-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                LoadedShaderPack surfaceOnly = ShaderPackLoader.loadFromDirectory(packDir);
                assertTrue(surfaceOnly.hasSurfaceShader());
                assertFalse(surfaceOnly.hasPostShader());

                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults().withShaderPack(surfaceOnly);
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    assertTrue(pipeline.isFusedResolveActive(),
                        "Surface-only shaderpack must use fused direct resolve");

                    int matWhite = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_white", 0.5f, 0.5f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matWhite, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 18.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();

                        int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] blueTinted = unpackRgb(colorReadback, cx);
                        assertTrue(blueTinted[2] > blueTinted[0] + 80,
                            "Expected surface-only pack blue tint in fused direct mode, got "
                                + java.util.Arrays.toString(blueTinted));

                        LoadedShaderPack makeup = ShaderPackLoader.loadFromClasspath(
                            "makeup-ultra-fast", MvpPipelineHeadlessTest.class.getClassLoader()
                        );
                        pipeline.reloadShaderPack(makeup);
                        assertFalse(pipeline.isFusedResolveActive(),
                            "Pack with postShader must switch automatically to Split HDR Resolve + Composite");

                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        GL11C.glFinish();
                        int[] postRgb = unpackRgb(colorReadback, cx);
                        assertTrue(postRgb[0] > 120 && postRgb[1] > 120 && postRgb[2] > 120,
                            "Expected post-composite pack to render bright white quad, got "
                                + java.util.Arrays.toString(postRgb));
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void phase3MotionVectorsOctNormalAndSoftwareVrsGenerateValidOutputs() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase3-motion-vrs-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setMotionVrsEnabled(true);

                    int matWhite = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_white", 0.5f, 0.5f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matWhite, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    FloatBuffer rgReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT * 2);
                    int vrsW = Math.max(1, (WIDTH + 7) >>> 3);
                    int vrsH = Math.max(1, (HEIGHT + 7) >>> 3);
                    ByteBuffer vrsReadback = MemoryUtil.memAlloc(vrsW * vrsH);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 70.0, 18.0, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(9.0, 70.0, 18.0, 8.0, 70.0, 18.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(
                            0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 2, 0.0f, 1.0f, 1
                        );
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        assertTrue(pipeline.lastMotionVecTexId() > 0, "Expected motion vector texture handle");
                        assertTrue(pipeline.lastOctNormalTexId() > 0, "Expected oct normal texture handle");
                        assertTrue(pipeline.lastVrsMaskTexId() > 0, "Expected VRS mask texture handle");

                        int cx = WIDTH / 2;
                        int cy = HEIGHT / 2;
                        int centerRgIdx = (cy * WIDTH + cx) * 2;

                        GL45C.glGetTextureImage(
                            pipeline.lastOctNormalTexId(), 0, GL30C.GL_RG, GL11C.GL_FLOAT, rgReadback
                        );
                        float octX = rgReadback.get(centerRgIdx);
                        float octY = rgReadback.get(centerRgIdx + 1);
                        float decodedZ = 1.0f - Math.abs(octX) - Math.abs(octY);
                        assertTrue(decodedZ > 0.85f,
                            "Expected +Z facing octahedral normal, got (" + octX + ", " + octY + "), z=" + decodedZ);

                        GL45C.glGetTextureImage(
                            pipeline.lastMotionVecTexId(), 0, GL30C.GL_RG, GL11C.GL_FLOAT, rgReadback
                        );
                        float mvX = rgReadback.get(centerRgIdx);
                        float mvY = rgReadback.get(centerRgIdx + 1);
                        assertTrue(Math.abs(mvX) > 1e-3f && Math.abs(mvX) < 0.5f,
                            "Expected non-zero horizontal motion vector after +1m camera shift, got " + mvX);
                        assertTrue(Math.abs(mvY) < 0.02f, "Expected negligible vertical motion, got " + mvY);

                        GL45C.glGetTextureImage(
                            pipeline.lastVrsMaskTexId(), 0, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_BYTE, vrsReadback
                        );
                        int tileVrs = vrsReadback.get((cy >>> 3) * vrsW + (cx >>> 3)) & 0xFF;
                        assertTrue(tileVrs == 1 || tileVrs == 2 || tileVrs == 4,
                            "Expected VRS rate 1/2/4, got " + tileVrs);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(rgReadback);
                        MemoryUtil.memFree(vrsReadback);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void phase3HybridShadowsDdaShadowMapAndClusteredLightsRenderCleanly() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase3-shadow-clustered-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setMotionVrsEnabled(true);
                    pipeline.setHybridShadowsEnabled(true);
                    pipeline.setClusteredLightsEnabled(true);

                    int matWhite = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_white", 0.5f, 0.5f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(2, 0)
                    );
                    long solidMaskPtr = MemoryUtil.nmemCalloc(1L, VoxelSectionMaskLayout.SIZE_BYTES);
                    long approxMaskPtr = MemoryUtil.nmemCalloc(1L, VoxelSectionMaskLayout.SIZE_BYTES);
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        // Place solid voxel blockers near the top-right in front of the +Z quad so 2-level DDA finds occlusion
                        for (int bz = 6; bz <= 10; bz++) {
                            for (int by = 8; by <= 10; by++) {
                                VoxelSectionMaskLayout.setVoxel(solidMaskPtr, 9, by, bz, true);
                                VoxelSectionMaskLayout.setVoxel(approxMaskPtr, 9, by, bz, true);
                            }
                        }
                        pipeline.uploadSectionVoxelMasks(secId, solidMaskPtr, approxMaskPtr);

                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matWhite, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(solidMaskPtr);
                        MemoryUtil.nmemFree(approxMaskPtr);
                        MemoryUtil.nmemFree(qPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 18.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    FloatBuffer shadowAoReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT * 2);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        pipeline.clusteredLightManager().beginFrameLights();
                        pipeline.clusteredLightManager().addPointLight(0.0f, 0.0f, -10.5f, 8.0f, 1.0f, 0.05f, 0.05f, 4.0f);

                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(camX, camY, camZ, camX, camY, camZ, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(
                            0.0f, 0.0f, 1.0f, 0.25f, 0.0f, 0.0f, WIDTH, HEIGHT, 1, 0.0f, 0.15f, 0
                        );
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                        colorReadback.clear();
                        GL45C.glGetTextureImage(
                            vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback
                        );

                        assertTrue(pipeline.lastShadowMapRedrawn(), "First hybrid-shadow frame must redraw shadow map");
                        assertTrue(pipeline.lastShadowAoTexId() > 0, "Expected hybrid shadow+AO texture handle");

                        GL45C.glGetTextureImage(
                            pipeline.lastShadowAoTexId(), 0, GL30C.GL_RG, GL11C.GL_FLOAT, shadowAoReadback
                        );
                        int centerRgIdx = ((HEIGHT / 2) * WIDTH + (WIDTH / 2)) * 2;
                        float sunVis = shadowAoReadback.get(centerRgIdx);
                        float ao = shadowAoReadback.get(centerRgIdx + 1);
                        assertTrue(sunVis >= 0.0f && sunVis <= 1.0f, "Invalid sunVis: " + sunVis);
                        assertTrue(ao > 0.0f && ao <= 1.0f, "Invalid AO factor: " + ao);

                        int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] litRgb = unpackRgb(colorReadback, cx);
                        assertTrue(litRgb[0] > litRgb[2] + 30,
                            "Expected red clustered point light to tint white surface warm red, got "
                                + java.util.Arrays.toString(litRgb));

                        // Second static frame must reuse cached orthographic shadow map (sun angle unchanged)
                        pipeline.clusteredLightManager().beginFrameLights();
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        assertFalse(pipeline.lastShadowMapRedrawn(),
                            "Static second frame should reuse cached orthographic shadow map");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                        MemoryUtil.memFree(shadowAoReadback);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void phase4WaterSsrAndWeightedBlendedOitRenderCleanlyWithZeroGlErrors() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase4-translucent-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setTranslucentPassEnabled(true);

                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int matGlass = pipeline.materialRegistry().registerAtlasSprite(
                        "test:semi_glass", 0.5f, 0.5f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    long tPtr = MemoryUtil.nmemAlloc(TranslucentQuadLayout.SIZE_BYTES * 2L);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);

                        // Water quad in front at z=8 + OIT semi-transparent white quad at z=9
                        TranslucentQuadLayout.write(
                            tPtr,
                            4f, 5f, 8f, 8f, 0f, 0f, 0f, 6f, 0f,
                            matGlass, 1f, 1f, 1f, 1f, 0f, 0f,
                            0f, 0f, 1f, 1f, secId,
                            TranslucentQuadLayout.FLAG_IS_FLUID | TranslucentQuadLayout.FLAG_IS_WATER
                        );
                        TranslucentQuadLayout.write(
                            tPtr + TranslucentQuadLayout.SIZE_BYTES,
                            4f, 5f, 9f, 8f, 0f, 0f, 0f, 6f, 0f,
                            matGlass, 1f, 1f, 1f, 1f, 0f, 0f,
                            0f, 0f, 1f, 1f, secId,
                            TranslucentQuadLayout.FLAG_DOUBLE_SIDED
                        );
                        pipeline.translucentManager().addSectionQuads(
                            secId, TranslucentPassManager.BUCKET_WATER_SSR, tPtr, 1
                        );
                        pipeline.translucentManager().addSectionQuads(
                            secId, TranslucentPassManager.BUCKET_OIT_TRANSLUCENT, tPtr + TranslucentQuadLayout.SIZE_BYTES, 1
                        );
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                        MemoryUtil.nmemFree(tPtr);
                    }

                    double camX = 8.0, camY = 70.0, camZ = 18.0;
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            camX, camY, camZ, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] blended = unpackRgb(colorReadback, cx);
                        assertTrue(blended[0] > 40 && blended[2] > 20,
                            "Expected blended translucent water/OIT + red backdrop, got " + java.util.Arrays.toString(blended));
                        assertSkyPixel(colorReadback, depthReadback, 2, 2);
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void phase4Layer2MeshletCullGpuParticlesMsdfTextAndDirtyGuiRunCleanly() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase4-layer2-particles-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D guiCacheTex = new GlTexture2D();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    ByteBuffer guiPx = makeSolidRgba(WIDTH, HEIGHT, 0, 0, 255, 128);
                    try {
                        guiCacheTex.allocateImmutable(1, GL30C.GL_RGBA8, WIDTH, HEIGHT);
                        guiCacheTex.uploadSubImage(0, 0, 0, WIDTH, HEIGHT, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, guiPx);
                    } finally {
                        MemoryUtil.memFree(guiPx);
                    }

                    pipeline.setLayer2Enabled(true);
                    pipeline.setGpuParticlesEnabled(true);
                    pipeline.setMsdfTextEnabled(true);
                    pipeline.setDirtyGuiEnabled(true);

                    int matGreen = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_green", 0.5f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    float[] modelVerts = new float[]{
                        -2f, -2f, 0f, 0f, 0f, 0f, 1f, 0f,
                         2f, -2f, 0f, 1f, 0f, 0f, 1f, 0f,
                         2f,  2f, 0f, 1f, 0f, 0f, 1f, 1f,
                        -2f, -2f, 0f, 0f, 0f, 0f, 1f, 0f,
                         2f,  2f, 0f, 1f, 0f, 0f, 1f, 1f,
                        -2f,  2f, 0f, 0f, 0f, 0f, 1f, 1f
                    };
                    Layer2InstanceManager.BakedModelHandle model = pipeline.layer2Manager().registerBakedTriangles(modelVerts, 6);
                    int poseId = pipeline.layer2Manager().allocatePoseTransform(
                        1f, 0f, 0f, 0f,
                        0f, 1f, 0f, 0f,
                        0f, 0f, 1f, -6f
                    );
                    pipeline.layer2Manager().addInstance(model, poseId, matGreen, 0x00F000F0, 0);

                    pipeline.layer3DynamicRing().beginFrame();
                    pipeline.layer3DynamicRing().appendTriangleCamRel(
                        -1f, -1f, -5f, 0f, 0f,
                         1f, -1f, -5f, 1f, 0f,
                         0f,  1f, -5f, 0.5f, 1f,
                        matGreen, 0xFFFFFFFF, 0x00F000F0, 0f, 0f, 1f
                    );
                    pipeline.gpuParticles().emitParticle(
                        0f, 0f, -4f, 0f, 0.5f, 0f, 2.0f, 0, 0xFF00FF00, 0x00F000F0, GpuParticleSystem.FLAG_GRAVITY
                    );
                    pipeline.msdfTextRenderer().beginFrame();
                    pipeline.msdfTextRenderer().addGlyph(10f, 10f, 16f, 16f, 0f, 0f, 1f, 1f, 0xFFFFFFFF, 0);

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 70.0, 18.0, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int cx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] l2Rgb = unpackRgb(colorReadback, cx);
                        assertTrue(l2Rgb[1] > l2Rgb[0] + 60,
                            "Expected green Layer 2/3 entity & particle rendering at center, got " + java.util.Arrays.toString(l2Rgb));

                        // Also test MSDF batch & Dirty-GUI cache composite onto vanilla FBO with 0 GL errors
                        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, vanillaFbo.id());
                        pipeline.renderMsdfBatchToCurrentFbo(blockAtlas.id(), WIDTH, HEIGHT);
                        pipeline.blitCachedGuiTexture(guiCacheTex.id(), WIDTH, HEIGHT);
                        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
                        GL11C.glFinish();
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void phase5SkyLutVolumetricCloudsTaauDrsBloomAndVoxelClipmapsRenderCleanly() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-phase5-post-clipmap-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setAtmosphereCloudsEnabled(true);
                    pipeline.setTaauDrsEnabled(true);
                    pipeline.setVoxelClipmapsEnabled(true);

                    // Populate foreground section + far clipmap chunk column directly ahead at chunkZ = -8 (worldZ = -128)
                    int matRed = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_red", 0.0f, 0.0f, 0.5f, 0.5f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matRed, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }
                    pipeline.voxelClipmapCache().setRenderDistanceBlocks(256);
                    pipeline.voxelClipmapCache().putCompressedColumn(
                        0, -8, 96, 40, 0xFF33AA44, new byte[]{1, 1, 2, 2}
                    );

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, SKY_R).put(1, SKY_G).put(2, SKY_B).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 70.0, 18.0, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(8.5, 70.0, 18.0, 8.0, 70.0, 18.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(
                            0.35f, 0.85f, 0.39f, 1.0f, 0.25f, -0.15f, WIDTH, HEIGHT, 2, 0.0f, 0.90f, 1
                        );
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();

                        colorReadback.clear();
                        GL45C.glGetTextureImage(
                            vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, colorReadback
                        );

                        assertTrue(pipeline.skyLutTexId() > 0, "Expected allocated 256x128 Sky LUT texture");
                        int cornerPx = findSamplePixel(colorReadback, WIDTH, HEIGHT, 4, 4, HEIGHT - 8, HEIGHT - 8);
                        int[] skyCloudRgb = unpackRgb(colorReadback, cornerPx);
                        assertTrue(skyCloudRgb[2] > 30,
                            "Expected atmosphere sky LUT + cloud output in upper sky, got "
                                + java.util.Arrays.toString(skyCloudRgb));

                        int centerPx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] fgRgb = unpackRgb(colorReadback, centerPx);
                        assertTrue(fgRgb[0] > fgRgb[2] + 30,
                            "Expected tonemapped red foreground quad preserved after TAAU+Bloom, got "
                                + java.util.Arrays.toString(fgRgb));
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void customSkyAndShaderpackSkyShaderWriteSkyPixelsWithoutBeingDiscarded() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-custom-sky-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.25f, -0.968f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer sentinelColor = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    // Sentinel magenta (1, 0, 1) proves when composite_to_vanilla discards vs overwrites sky
                    sentinelColor.put(0, 1.0f).put(1, 0.0f).put(2, 1.0f).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 70.0, 18.0, view, proj, 0, sentinelColor, clearDepthBuf, colorReadback, depthReadback
                        );
                        int centerPx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] defaultSkyRgb = unpackRgb(colorReadback, centerPx);
                        assertEquals(255, defaultSkyRgb[0], "Default mode should discard sky and keep vanilla sentinel R");
                        assertEquals(0, defaultSkyRgb[1], "Default mode should discard sky and keep vanilla sentinel G");
                        assertEquals(255, defaultSkyRgb[2], "Default mode should discard sky and keep vanilla sentinel B");

                        // Load makeup-ultra-fast with skyShader -> custom sky replaces magenta sentinel cleanly
                        var makeup = org.sakus.europium.pipeline.shaderpack.ShaderPackLoader.resolvePack(
                            "makeup-ultra-fast", List.of(), MvpPipelineHeadlessTest.class.getClassLoader()
                        );
                        pipeline.reloadShaderPack(makeup);
                        pipeline.setAtmosphereCloudsEnabled(true);
                        pipeline.environmentState().setSkyAndWeather(
                            0.47f, 0.66f, 1.0f, 0.0f, 0.70f, 0.82f, 1.0f, 0.0f, 0.0f
                        );
                        pipeline.environmentState().setCelestialAndDimension(
                            1.0f, 0.96f, 0.88f, 0.25f, -0.35f, -0.85f, -0.39f, 0.0f, 0.0f
                        );
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 70.0, 18.0, view, proj, 1, sentinelColor, clearDepthBuf, colorReadback, depthReadback
                        );
                        int[] customSkyRgb = unpackRgb(colorReadback, centerPx);
                        assertTrue(customSkyRgb[1] > 80 && customSkyRgb[2] > 90,
                            "Expected shaderpack skyShader output overwriting sentinel magenta, got "
                                + java.util.Arrays.toString(customSkyRgb));
                        assertEquals(1.0f, depthReadback.get((HEIGHT / 2) * WIDTH + (WIDTH / 2)), 1e-4f,
                            "Custom sky pixels must write far depth 1.0 so entities/hands render in front");
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(sentinelColor);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void handheldAndClusteredDynamicLightsIlluminateDarkCaveGeometry() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-dynamic-light-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matWhite = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_white", 0.5f, 0.5f, 1.0f, 1.0f, 0.0f
                    );
                    // Pitch dark cave (skyLight = 0, blockLight = 0)
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(0, 0)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 4, 4, 12, 8, 3, false, 0, matWhite, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 4f, 5f, 14f, 12f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    float[] view = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, view);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 72.0, 10.0, view, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int centerPx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] darkRgb = unpackRgb(colorReadback, centerPx);
                        int darkSum = darkRgb[0] + darkRgb[1] + darkRgb[2];

                        // Enable dynamic lights: warm handheld torch + cyan clustered entity light nearby
                        pipeline.setClusteredLightsEnabled(true);
                        pipeline.environmentState().setHeldLightMain(0.2f, 0.0f, -0.5f, 14.0f, 1.0f, 0.72f, 0.35f, 1.3f);
                        pipeline.clusteredLightManager().beginFrameLights();
                        pipeline.clusteredLightManager().addPointLight(0.0f, 0.0f, -3.5f, 10.0f, 0.25f, 0.85f, 1.0f, 1.1f);

                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 72.0, 10.0, view, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int[] litRgb = unpackRgb(colorReadback, centerPx);
                        int litSum = litRgb[0] + litRgb[1] + litRgb[2];
                        assertTrue(litSum > darkSum + 120,
                            "Expected handheld + clustered dynamic lights to brighten dark cave wall, dark="
                                + java.util.Arrays.toString(darkRgb) + " lit=" + java.util.Arrays.toString(litRgb));
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void skyboxRemainsLockedUnderCameraBobbingTranslation() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-skybox-bob-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                var pack = org.sakus.europium.pipeline.shaderpack.ShaderPackLoader.resolvePack(
                    "makeup-ultra-fast", List.of(), MvpPipelineHeadlessTest.class.getClassLoader()
                );
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults().withShaderPack(pack);
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    pipeline.setAtmosphereCloudsEnabled(true);
                    // Disable dynamic wind tick drift by rendering tick 0 twice with view-bobbing translation only
                    float[] view = new float[16];
                    float[] bobbedView = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.35f, 0.35f, -0.87f, 0.0f, 1.0f, 0.0f, view);
                    System.arraycopy(view, 0, bobbedView, 0, 16);
                    bobbedView[12] += 0.14f;
                    bobbedView[13] -= 0.10f;
                    bobbedView[14] += 0.08f;
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer staticRgb = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    ByteBuffer bobbedRgb = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        pipeline.environmentState().setSkyAndWeather(0.47f, 0.66f, 1.0f, 0.0f, 0.7f, 0.82f, 1.0f, 0.0f, 0.0f);
                        pipeline.environmentState().setCelestialAndDimension(1.0f, 0.96f, 0.88f, 0.25f, -0.35f, -0.35f, 0.87f, 0.0f, 0.0f);

                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(8.0, 70.0, 18.0, 8.0, 70.0, 18.0, view, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.35f, 0.35f, -0.87f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 0, 0.0f, 1.0f, 0);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                        staticRgb.clear();
                        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, staticRgb);

                        clearColorBuf.position(0).limit(4);
                        clearDepthBuf.position(0).limit(1);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_COLOR, 0, clearColorBuf);
                        GL45C.glClearNamedFramebufferfv(vanillaFbo.id(), GL11C.GL_DEPTH, 0, clearDepthBuf);
                        pipeline.frameState().updateFromMatrices(8.0, 70.0, 18.0, 8.0, 70.0, 18.0, bobbedView, view, proj);
                        pipeline.frameState().setLightingAndTiming(0.35f, 0.35f, -0.87f, 1.0f, 0.0f, 0.0f, WIDTH, HEIGHT, 0, 0.0f, 1.0f, 1);
                        pipeline.renderFrame(vanillaFbo.id(), WIDTH, HEIGHT, blockAtlas.id());
                        GL11C.glFinish();
                        bobbedRgb.clear();
                        GL45C.glGetTextureImage(vanillaColorTex.id(), 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, bobbedRgb);

                        int maxDelta = 0;
                        for (int y = HEIGHT / 4; y < (HEIGHT * 3) / 4; y += 8) {
                            for (int x = WIDTH / 4; x < (WIDTH * 3) / 4; x += 8) {
                                int idx = (y * WIDTH + x) * 4;
                                int[] a = unpackRgb(staticRgb, idx);
                                int[] b = unpackRgb(bobbedRgb, idx);
                                maxDelta = Math.max(maxDelta, Math.abs(a[0] - b[0]));
                                maxDelta = Math.max(maxDelta, Math.abs(a[1] - b[1]));
                                maxDelta = Math.max(maxDelta, Math.abs(a[2] - b[2]));
                            }
                        }
                        assertTrue(maxDelta <= 6,
                            "View-bobbing translation must not shift skybox/sun pixels (maxDelta=" + maxDelta + ")");
                    } finally {
                        MemoryUtil.memFree(staticRgb);
                        MemoryUtil.memFree(bobbedRgb);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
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
    void shaderpacksProduceDistinctSkiesAndHandheldLightsWorkInHdrMode() throws Exception {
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

            window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "iris-packs-and-water-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                MvpRenderPipeline.Config cfg = MvpRenderPipeline.Config.defaults();
                try (
                    GlTexture2D blockAtlas = createSyntheticBlockAtlas();
                    GlTexture2D vanillaColorTex = new GlTexture2D();
                    GlTexture2D vanillaDepthTex = new GlTexture2D();
                    GlFramebuffer vanillaFbo = new GlFramebuffer();
                    MvpRenderPipeline pipeline = new MvpRenderPipeline(WIDTH, HEIGHT, cfg)
                ) {
                    setupVanillaTarget(vanillaColorTex, vanillaDepthTex, vanillaFbo);
                    int matWhite = pipeline.materialRegistry().registerAtlasSprite(
                        "test:solid_white", 0.5f, 0.5f, 1.0f, 1.0f, 0.0f
                    );
                    int secId = pipeline.sectionTable().loadSection(
                        0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(0, 0)
                    );
                    long qPtr = MemoryUtil.nmemAlloc(PackedAxisQuadLayout.SIZE_BYTES);
                    try {
                        PackedAxisQuadLayout.write(qPtr, 2, 0, 4, 12, 8, 3, false, 0, matWhite, 0, secId, 0);
                        pipeline.uploadAxisQuads(secId, qPtr, 1, false, 3, false, 2f, 0f, 5f, 14f, 8f, 5f);
                    } finally {
                        MemoryUtil.nmemFree(qPtr);
                    }

                    float[] skyView = new float[16];
                    float[] caveView = new float[16];
                    float[] proj = new float[16];
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.35f, -0.937f, 0.0f, 1.0f, 0.0f, skyView);
                    CameraRelativeFrameState.buildLookDirectionViewMatrix(0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, caveView);
                    CameraRelativeFrameState.buildVanillaPerspectiveMatrix(
                        (float) Math.toRadians(70.0), (float) WIDTH / (float) HEIGHT, 0.05f, 512.0f, proj
                    );

                    ByteBuffer colorReadback = MemoryUtil.memAlloc(WIDTH * HEIGHT * 4);
                    FloatBuffer depthReadback = MemoryUtil.memAllocFloat(WIDTH * HEIGHT);
                    FloatBuffer clearColorBuf = MemoryUtil.memAllocFloat(4);
                    FloatBuffer clearDepthBuf = MemoryUtil.memAllocFloat(1);
                    clearColorBuf.put(0, 0.0f).put(1, 0.0f).put(2, 0.0f).put(3, 1.0f);
                    clearDepthBuf.put(0, 1.0f);
                    try {
                        pipeline.setAtmosphereCloudsEnabled(true);
                        pipeline.environmentState().setSkyAndWeather(0.47f, 0.66f, 1.0f, 0.0f, 0.7f, 0.82f, 1.0f, 0.0f, 0.0f);
                        pipeline.environmentState().setCelestialAndDimension(1.0f, 0.96f, 0.88f, 0.25f, -0.35f, -0.85f, -0.39f, 0.0f, 0.0f);

                        var makeup = org.sakus.europium.pipeline.shaderpack.ShaderPackLoader.resolvePack(
                            "makeup-ultra-fast", List.of(), MvpPipelineHeadlessTest.class.getClassLoader()
                        );
                        var mellow = org.sakus.europium.pipeline.shaderpack.ShaderPackLoader.resolvePack(
                            "mellow", List.of(), MvpPipelineHeadlessTest.class.getClassLoader()
                        );
                        pipeline.reloadShaderPack(makeup);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 68.0, 28.0, skyView, proj, 0, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int skyPx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, (HEIGHT * 3) / 4, (HEIGHT * 3) / 4);
                        int[] makeupSky = unpackRgb(colorReadback, skyPx);

                        pipeline.reloadShaderPack(mellow);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 68.0, 28.0, skyView, proj, 1, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int[] mellowSky = unpackRgb(colorReadback, skyPx);
                        int skyDiff = Math.abs(makeupSky[0] - mellowSky[0])
                            + Math.abs(makeupSky[1] - mellowSky[1])
                            + Math.abs(makeupSky[2] - mellowSky[2]);
                        assertTrue(skyDiff > 12,
                            "Expected distinct shaderpacks to produce noticeably different sky/cloud colors: makeup="
                                + java.util.Arrays.toString(makeupSky) + " mellow=" + java.util.Arrays.toString(mellowSky));

                        // Verify handheld torch brightly illuminates dark cave quad under HDR shaderpack mode
                        pipeline.reloadShaderPack(makeup);
                        pipeline.setClusteredLightsEnabled(false);
                        pipeline.environmentState().clearHeldLights();
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 68.0, 10.0, caveView, proj, 2, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int centerPx = findSamplePixel(colorReadback, WIDTH, HEIGHT, WIDTH / 2, WIDTH / 2, HEIGHT / 2, HEIGHT / 2);
                        int[] caveDark = unpackRgb(colorReadback, centerPx);

                        pipeline.setClusteredLightsEnabled(true);
                        pipeline.setTranslucentPassEnabled(true);
                        pipeline.environmentState().setSkyAndWeather(0.47f, 0.66f, 1.0f, 0.85f, 0.5f, 0.6f, 0.7f, 0.0f, 1.0f);
                        pipeline.environmentState().setHeldLightMain(0.2f, 0.0f, -0.5f, 14.0f, 1.0f, 0.68f, 0.32f, 1.25f);
                        renderAndReadCenter(
                            pipeline, vanillaFbo, vanillaColorTex, vanillaDepthTex, blockAtlas,
                            8.0, 68.0, 10.0, caveView, proj, 3, clearColorBuf, clearDepthBuf, colorReadback, depthReadback
                        );
                        int[] caveLit = unpackRgb(colorReadback, centerPx);
                        int caveDarkSum = caveDark[0] + caveDark[1] + caveDark[2];
                        int caveLitSum = caveLit[0] + caveLit[1] + caveLit[2];
                        assertTrue(caveLitSum > caveDarkSum + 140 && caveLit[0] > caveLit[2] + 20,
                            "Expected held torch to warmly illuminate dark cave in shaderpack HDR mode: dark="
                                + java.util.Arrays.toString(caveDark) + " lit=" + java.util.Arrays.toString(caveLit));
                    } finally {
                        MemoryUtil.memFree(colorReadback);
                        MemoryUtil.memFree(depthReadback);
                        MemoryUtil.memFree(clearColorBuf);
                        MemoryUtil.memFree(clearDepthBuf);
                    }
                }
                assertEquals(0, debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug errors, got: " + debugMessenger.recentMessages());
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }

    private static ByteBuffer makeSolidRgba(int w, int h, int r, int g, int b, int a) {
        ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
        for (int i = 0; i < w * h; i++) {
            buf.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
        }
        buf.flip();
        return buf;
    }

    private static ByteBuffer makeCutoutBorderRgba(int w, int h, int r, int g, int b) {
        ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean inside = x >= w / 4 && x < (w * 3) / 4 && y >= h / 4 && y < (h * 3) / 4;
                buf.put((byte) r).put((byte) g).put((byte) b).put((byte) (inside ? 255 : 0));
            }
        }
        buf.flip();
        return buf;
    }

    private static int findSamplePixel(ByteBuffer rgba, int width, int height, int x0, int x1, int y0, int y1) {
        int cx = Math.min(width - 1, Math.max(0, (x0 + x1) / 2));
        int cy = Math.min(height - 1, Math.max(0, (y0 + y1) / 2));
        return (cy * width + cx) * 4;
    }

    private static int[] unpackRgb(ByteBuffer rgba, int byteOffset) {
        return new int[]{
            rgba.get(byteOffset) & 0xFF,
            rgba.get(byteOffset + 1) & 0xFF,
            rgba.get(byteOffset + 2) & 0xFF
        };
    }
}
