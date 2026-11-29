package com.irisoptimize.pipeline.mvp;

import com.irisoptimize.coregl.GlCapabilityLimits;
import com.irisoptimize.coregl.debug.GlDebugMessenger;
import com.irisoptimize.coregl.dsa.GlFramebuffer;
import com.irisoptimize.coregl.dsa.GlTexture2D;
import com.irisoptimize.coregl.dsa.GlVertexArray;
import com.irisoptimize.coregl.layout.PackedAxisQuadLayout;
import com.irisoptimize.coregl.layout.SectionInfoLayout;
import com.irisoptimize.coregl.layout.SubVoxelQuadLayout;
import com.irisoptimize.coregl.math.ReversedZMath;
import com.irisoptimize.pipeline.section.CameraRelativeFrameState;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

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
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_3A_OPAQUE));
                    assertTrue(pipeline.profiler().hasPassSample(MvpRenderPipeline.PASS_3B_CUTOUT));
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

                        // 2. Layer 1a PackedAxisQuad renders opaque red and writes valid vanilla depth
                        int axisIdx = (axisPx[1] * WIDTH + axisPx[0]) * 4;
                        int axisR = colorReadback.get(axisIdx) & 0xFF;
                        int axisG = colorReadback.get(axisIdx + 1) & 0xFF;
                        int axisB = colorReadback.get(axisIdx + 2) & 0xFF;
                        float axisDepth = depthReadback.get(axisPx[1] * WIDTH + axisPx[0]);
                        assertTrue(axisR > 180 && axisG < 70 && axisB < 70,
                            "Expected red axis quad pixel, got RGB=(" + axisR + "," + axisG + "," + axisB + ")");
                        assertTrue(axisDepth > 0.0f && axisDepth < 1.0f, "Expected terrain depth in (0,1), got " + axisDepth);

                        // 3. Layer 1b opaque SubVoxelQuad renders opaque green and writes valid vanilla depth
                        int subIdx = (subOpaquePx[1] * WIDTH + subOpaquePx[0]) * 4;
                        int subR = colorReadback.get(subIdx) & 0xFF;
                        int subG = colorReadback.get(subIdx + 1) & 0xFF;
                        int subB = colorReadback.get(subIdx + 2) & 0xFF;
                        float subDepth = depthReadback.get(subOpaquePx[1] * WIDTH + subOpaquePx[0]);
                        assertTrue(subG > 180 && subR < 70 && subB < 70,
                            "Expected green SubVoxel quad pixel, got RGB=(" + subR + "," + subG + "," + subB + ")");
                        assertTrue(subDepth > 0.0f && subDepth < 1.0f, "Expected terrain depth in (0,1), got " + subDepth);

                        // 4. Cutout alpha=0 border texel MUST be discarded -> sky blue & depth == 1.0 preserved
                        assertSkyPixel(colorReadback, depthReadback, cutoutBorderPx[0], cutoutBorderPx[1]);

                        // 5. Cutout alpha=1 center texel MUST render cyan and write valid vanilla depth
                        int cutIdx = (cutoutCenterPx[1] * WIDTH + cutoutCenterPx[0]) * 4;
                        int cutR = colorReadback.get(cutIdx) & 0xFF;
                        int cutG = colorReadback.get(cutIdx + 1) & 0xFF;
                        int cutB = colorReadback.get(cutIdx + 2) & 0xFF;
                        float cutDepth = depthReadback.get(cutoutCenterPx[1] * WIDTH + cutoutCenterPx[0]);
                        assertTrue(cutB > 180 && cutG > 160 && cutR < 70,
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
}
