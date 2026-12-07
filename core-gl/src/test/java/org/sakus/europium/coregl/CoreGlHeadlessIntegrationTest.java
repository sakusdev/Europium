package org.sakus.europium.coregl;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.sakus.europium.coregl.debug.GlDebugMessenger;
import org.sakus.europium.coregl.debug.GlTimestampProfiler;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.dsa.GlFramebuffer;
import org.sakus.europium.coregl.dsa.GlSampler;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.sakus.europium.coregl.dsa.GlVertexArray;
import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.sakus.europium.coregl.shader.ProgramBinaryCache;
import org.sakus.europium.coregl.state.GlStateTracker;
import org.sakus.europium.coregl.state.VanillaGlStateGuard;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CoreGlHeadlessIntegrationTest {

    @Test
    void exercisesDsaRingDmaShaderCacheStateGuardAndProfilerOnRealGl46Context(@TempDir Path tempDir) throws Exception {
        GLFWErrorCallback errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();
        boolean glfwInitialized = GLFW.glfwInit();
        Assumptions.assumeTrue(glfwInitialized, "GLFW failed to initialize in this environment");

        long window = 0L;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_DEBUG_CONTEXT, GLFW.GLFW_TRUE);

            window = GLFW.glfwCreateWindow(64, 64, "iris-coregl-headless-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                // 1. Verify mandatory GL 4.6 Core capability limits (SPEC §7.2)
                GlCapabilityLimits limits = GlCapabilityLimits.queryFromCurrentContext();
                GlCapabilityLimits.ValidationResult validation = limits.validate();
                assertTrue(
                    validation.passed(),
                    "Expected GL 4.6 Core limits to pass, failures: " + validation.failureReasons()
                );

                // 2. Test DSA wrappers: GlBuffer, GlTexture2D, GlFramebuffer, GlVertexArray
                try (
                    GlTexture2D vbufTex = new GlTexture2D();
                    GlTexture2D colorTex = new GlTexture2D();
                    GlTexture2D depthTex = new GlTexture2D();
                    GlFramebuffer fbo = new GlFramebuffer();
                    GlVertexArray emptyVao = new GlVertexArray();
                    GlBuffer deviceInSsbo = new GlBuffer();
                    GlBuffer deviceOutSsbo = new GlBuffer();
                    ExplicitFlushRingBuffer ringBuffer = new ExplicitFlushRingBuffer(4096L, 3);
                    GlTimestampProfiler profiler = new GlTimestampProfiler(3, 8)
                ) {
                    vbufTex.allocateImmutable(1, GL30C.GL_R32UI, 64, 64);
                    vbufTex.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    vbufTex.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);

                    colorTex.allocateImmutable(1, GL11C.GL_RGBA8, 64, 64);
                    ByteBuffer pixelUpload = MemoryUtil.memAlloc(4);
                    try {
                        pixelUpload.put((byte) 0x10).put((byte) 0x20).put((byte) 0x30).put((byte) 0xFF).flip();
                        colorTex.uploadSubImage(0, 0, 0, 1, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixelUpload);
                    } finally {
                        MemoryUtil.memFree(pixelUpload);
                    }

                    depthTex.allocateImmutable(1, GL30C.GL_DEPTH_COMPONENT32F, 64, 64);

                    fbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, vbufTex, 0);
                    fbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT1, colorTex, 0);
                    fbo.attachTexture(GL30C.GL_DEPTH_ATTACHMENT, depthTex, 0);
                    fbo.setDrawBuffers(GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_COLOR_ATTACHMENT1);
                    fbo.assertComplete();
                    fbo.clearColorUInt(0, 0, 0, 0, 0);
                    fbo.clearColorFloat(1, 0.0f, 0.0f, 0.0f, 1.0f);
                    fbo.clearDepth(0.0f);

                    deviceInSsbo.allocateImmutable(16L, 0);
                    deviceOutSsbo.allocateImmutable(16L, 0);
                    deviceOutSsbo.clearZero(GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT);

                    // 3. Test GlShaderCompiler + GlslPreprocessor + ProgramBinaryCache save & reload
                    GlslPreprocessor preprocessor = new GlslPreprocessor((currentFile, includePath) -> {
                        if ("common_scale.glsl".equals(includePath)) {
                            return new GlslPreprocessor.ResolvedInclude("common_scale.glsl", "const int SCALE_FACTOR = 2;\n");
                        }
                        return null;
                    });
                    GlShaderCompiler compiler = new GlShaderCompiler(preprocessor);
                    ProgramBinaryCache binaryCache = new ProgramBinaryCache(tempDir.resolve("shader-cache"));

                    String computeSrc = """
                        #version 460 core
                        #include "common_scale.glsl"
                        layout(local_size_x = 4, local_size_y = 1, local_size_z = 1) in;
                        layout(std430, binding = 0) readonly buffer InBuf { uint inVals[]; };
                        layout(std430, binding = 1) writeonly buffer OutBuf { uint outVals[]; };
                        void main() {
                            uint idx = gl_GlobalInvocationID.x;
                            outVals[idx] = inVals[idx] * uint(SCALE_FACTOR);
                        }
                        """;

                    Map<String, String> defines = Map.of("TEST_DEFINE", "1");
                    int computeProgram = compiler.compileComputeCached(
                        binaryCache,
                        "test_double.comp",
                        computeSrc,
                        defines,
                        false
                    );
                    assertTrue(computeProgram > 0);

                    String expanded = preprocessor.preprocess("test_double.comp", computeSrc);
                    String finalSource = GlShaderCompiler.injectDefinesAfterVersion(expanded, defines);
                    String cacheKey = ProgramBinaryCache.computeCacheKeyForCurrentContext(List.of(finalSource), defines);
                    int numFormats = GL11C.glGetInteger(GL41C.GL_NUM_PROGRAM_BINARY_FORMATS);
                    int reloadedProgram = 0;
                    if (numFormats > 0) {
                        assertTrue(Files.isRegularFile(binaryCache.cacheFileForKey(cacheKey)));
                        reloadedProgram = binaryCache.tryLoad(cacheKey);
                        assertTrue(reloadedProgram > 0, "Expected cached program binary to load and link");
                    }
                    int activeComputeProgram = reloadedProgram != 0 ? reloadedProgram : computeProgram;

                    String vertSrc = """
                        #version 460 core
                        flat out uint vVis;
                        void main() {
                            vec2 pts[3] = vec2[3](vec2(-1.0, -1.0), vec2(3.0, -1.0), vec2(-1.0, 3.0));
                            gl_Position = vec4(pts[gl_VertexID], 0.5, 1.0);
                            vVis = uint(gl_VertexID + 1);
                        }
                        """;
                    String fragSrc = """
                        #version 460 core
                        flat in uint vVis;
                        layout(location = 0) out uint outVBuf;
                        layout(location = 1) out vec4 outColor;
                        void main() {
                            outVBuf = vVis;
                            outColor = vec4(0.25, 0.5, 0.75, 1.0);
                        }
                        """;
                    int graphicsProgram = compiler.compileGraphics("tri.vert", vertSrc, "tri.frag", fragSrc);
                    assertTrue(graphicsProgram > 0);

                    try {
                        // 4. Test ExplicitFlushRingBuffer + StagingDmaTransfer (single flush + GPU-side copy + compute)
                        StagingDmaTransfer dmaTransfer = new StagingDmaTransfer(ringBuffer);
                        ExplicitFlushRingBuffer.Allocation alloc = new ExplicitFlushRingBuffer.Allocation();
                        GlStateTracker tracker = new GlStateTracker();
                        VanillaGlStateGuard stateGuard = new VanillaGlStateGuard();

                        // Establish baseline "vanilla" GL state before testing VanillaGlStateGuard
                        GL45C.glClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_NEGATIVE_ONE_TO_ONE);
                        GL11C.glDepthFunc(GL11C.GL_LEQUAL);
                        GL11C.glViewport(0, 0, 64, 64);
                        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
                        GL11C.glDisable(GL11C.GL_BLEND);
                        GL11C.glDisable(GL11C.GL_CULL_FACE);
                        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
                        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
                        GL30C.glBindVertexArray(0);
                        GL20C.glUseProgram(0);

                        for (int frame = 0; frame < 3; frame++) {
                            profiler.beginFrame();
                            ringBuffer.beginFrame();

                            int uploadPass = profiler.beginPass("Upload");
                            ringBuffer.allocate(16, 16, alloc);
                            MemoryUtil.memPutInt(alloc.writePtr, 11 + frame);
                            MemoryUtil.memPutInt(alloc.writePtr + 4, 22 + frame);
                            MemoryUtil.memPutInt(alloc.writePtr + 8, 33 + frame);
                            MemoryUtil.memPutInt(alloc.writePtr + 12, 44 + frame);
                            dmaTransfer.queueCopy(alloc.bufferOffset, deviceInSsbo, 0L, 16L);

                            int executedCopies = dmaTransfer.executePrologueCopies();
                            assertEquals(1, executedCopies);
                            assertEquals(1, ringBuffer.flushCountInCurrentFrame());
                            assertEquals(0, dmaTransfer.queuedCount());
                            profiler.endPass(uploadPass);

                            stateGuard.capture(tracker);
                            assertEquals(-1, tracker.activeProgram());

                            int computePass = profiler.beginPass("Compute");
                            GL42C.glMemoryBarrier(GL42C.GL_BUFFER_UPDATE_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
                            tracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                            tracker.setDepthFunc(GL11C.GL_GREATER);
                            tracker.setDepthTest(true);
                            tracker.setCullFace(true);
                            tracker.setBlend(true);
                            GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
                            GL11C.glViewport(4, 4, 32, 32);
                            GL13C.glActiveTexture(GL13C.GL_TEXTURE2);

                            tracker.useProgram(activeComputeProgram);
                            tracker.bindSsboBase(0, deviceInSsbo.id());
                            tracker.bindSsboBase(1, deviceOutSsbo.id());
                            GL43C.glDispatchCompute(1, 1, 1);
                            GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

                            tracker.bindFramebuffer(fbo.id());
                            tracker.bindVertexArray(emptyVao.id());
                            tracker.useProgram(graphicsProgram);
                            GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
                            profiler.endPass(computePass);

                            stateGuard.restore(tracker);
                            assertEquals(-1, tracker.activeProgram());

                            // Verify VanillaGlStateGuard restored exact vanilla state
                            assertEquals(GL45C.GL_LOWER_LEFT, GL11C.glGetInteger(GL45C.GL_CLIP_ORIGIN));
                            assertEquals(GL45C.GL_NEGATIVE_ONE_TO_ONE, GL11C.glGetInteger(GL45C.GL_CLIP_DEPTH_MODE));
                            assertEquals(GL11C.GL_LEQUAL, GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC));
                            assertEquals(0, GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING));
                            assertEquals(0, GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING));
                            assertEquals(0, GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING));
                            assertEquals(0, GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM));
                            assertEquals(GL13C.GL_TEXTURE0, GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE));
                            assertFalse(GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST));
                            assertFalse(GL11C.glIsEnabled(GL11C.GL_BLEND));
                            assertFalse(GL11C.glIsEnabled(GL11C.GL_CULL_FACE));

                            int[] vp = new int[4];
                            GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, vp);
                            assertArrayEquals(new int[]{0, 0, 64, 64}, vp);

                            ringBuffer.endFrame();
                            profiler.endFrame();
                        }

                        // Wait for GPU completion in test and verify DMA + compute output on device-local SSBO
                        GL11C.glFinish();
                        IntBuffer readBack = MemoryUtil.memAllocInt(4);
                        try {
                            GL45C.glGetNamedBufferSubData(deviceOutSsbo.id(), 0L, readBack);
                            assertEquals(26, readBack.get(0));
                            assertEquals(48, readBack.get(1));
                            assertEquals(70, readBack.get(2));
                            assertEquals(92, readBack.get(3));
                        } finally {
                            MemoryUtil.memFree(readBack);
                        }

                        profiler.pollAvailableResults();
                        assertTrue(profiler.hasPassSample("Upload"));
                        assertTrue(profiler.hasPassSample("Compute"));
                        assertTrue(profiler.getLastPassTimeMs("Upload") >= 0.0);
                        assertTrue(profiler.getLastPassTimeMs("Compute") >= 0.0);
                    } finally {
                        GL20C.glDeleteProgram(graphicsProgram);
                        GL20C.glDeleteProgram(computeProgram);
                        if (reloadedProgram != 0) {
                            GL20C.glDeleteProgram(reloadedProgram);
                        }
                    }
                }

                assertEquals(
                    0,
                    debugMessenger.highOrMediumCount(),
                    "Expected 0 HIGH/MEDIUM GL_KHR_debug messages, got: " + debugMessenger.recentMessages()
                );
            }

            // 5. Verify GlDebugMessenger synchronous flag, GlTimestampProfiler disabled no-op, and fast VanillaGlStateGuard
            try (GlDebugMessenger asyncMessenger = new GlDebugMessenger(false, false)) {
                assertFalse(asyncMessenger.isSynchronous());
                assertFalse(GL11C.glIsEnabled(GL43C.GL_DEBUG_OUTPUT_SYNCHRONOUS));
            }
            try (GlDebugMessenger syncMessenger = new GlDebugMessenger(false, true)) {
                assertTrue(syncMessenger.isSynchronous());
                assertTrue(GL11C.glIsEnabled(GL43C.GL_DEBUG_OUTPUT_SYNCHRONOUS));

                try (GlTimestampProfiler disabledProfiler = new GlTimestampProfiler(3, 4)) {
                    assertTrue(disabledProfiler.isEnabled());
                    disabledProfiler.setEnabled(false);
                    assertFalse(disabledProfiler.isEnabled());
                    disabledProfiler.beginFrame();
                    int handle = disabledProfiler.beginPass("DisabledPass");
                    assertEquals(-1, handle);
                    disabledProfiler.endPass(handle);
                    disabledProfiler.endFrame();
                    assertEquals(0, disabledProfiler.pollAvailableResults());
                    assertFalse(disabledProfiler.hasPassSample("DisabledPass"));
                    assertEquals(0, disabledProfiler.registeredPassCount());
                }

                VanillaGlStateGuard fastGuard = new VanillaGlStateGuard();
                GlStateTracker fastTracker = new GlStateTracker();
                GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB);
                fastGuard.enterKnownVanillaState(fastTracker, 0, 64, 64);
                assertFalse(GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB));
                fastTracker.setClipControl(GL45C.GL_LOWER_LEFT, GL45C.GL_ZERO_TO_ONE);
                fastTracker.setDepthFunc(GL11C.GL_GEQUAL);
                fastGuard.restore(fastTracker);
                assertEquals(GL45C.GL_NEGATIVE_ONE_TO_ONE, GL11C.glGetInteger(GL45C.GL_CLIP_DEPTH_MODE));
                assertEquals(GL11C.GL_LEQUAL, GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC));
                assertFalse(GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB));

                // Full capture/restore also preserves GL_FRAMEBUFFER_SRGB while disabling during pass
                GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB);
                fastGuard.capture(fastTracker);
                assertFalse(GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB));
                fastGuard.restore(fastTracker);
                assertTrue(GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB));
                GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);

                // 6. Test Modern GL 4.6 primitives: GlSampler + anisotropy, GlDebugLabels + groups,
                //    DSA invalidation, GlStateTracker multi-bind, VanillaGlStateGuard sampler capture/restore,
                //    and GlOptionalCapabilities.
                GlOptionalCapabilities optCaps = GlOptionalCapabilities.queryFromCurrentContext();
                assertNotNull(optCaps.summary());
                assertTrue(optCaps.maxAnisotropy() >= 1.0f);

                int errorsBeforeModern = syncMessenger.highOrMediumCount();
                try (
                    GlSampler samplerA = new GlSampler();
                    GlSampler samplerB = new GlSampler();
                    GlBuffer scratchSsboA = new GlBuffer();
                    GlBuffer scratchSsboB = new GlBuffer();
                    GlTexture2D transientTex = new GlTexture2D();
                    GlFramebuffer transientFbo = new GlFramebuffer()
                ) {
                    samplerA.setFilter(GL11C.GL_NEAREST, GL11C.GL_NEAREST);
                    samplerA.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    samplerA.setLabel("test_sampler_a");
                    samplerB.setFilter(GL11C.GL_LINEAR_MIPMAP_LINEAR, GL11C.GL_LINEAR);
                    samplerB.setWrap(GL12C.GL_CLAMP_TO_EDGE, GL12C.GL_CLAMP_TO_EDGE);
                    float appliedAniso = samplerB.setMaxAnisotropy(8.0f);
                    assertTrue(appliedAniso >= 1.0f && appliedAniso <= optCaps.maxAnisotropy());
                    samplerB.setLabel("test_sampler_b");

                    scratchSsboA.allocateImmutable(256L, 0);
                    scratchSsboA.setLabel("test_scratch_a");
                    scratchSsboB.allocateImmutable(256L, 0);
                    scratchSsboB.setLabel("test_scratch_b");
                    scratchSsboA.invalidateSubData(0L, 128L);
                    scratchSsboA.invalidateData();

                    transientTex.allocateImmutable(1, GL11C.GL_RGBA8, 16, 16);
                    transientTex.setLabel("test_transient_tex");
                    transientFbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, transientTex, 0);
                    transientFbo.setDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                    transientFbo.assertComplete();
                    transientFbo.setLabel("test_transient_fbo");
                    transientFbo.invalidateAttachment(GL30C.GL_COLOR_ATTACHMENT0);
                    transientTex.invalidateImage(0);

                    GlDebugLabels.pushGroup(42, "ModernGlSection");
                    try {
                        GL33C.glBindSampler(0, samplerA.id());
                        fastGuard.capture(fastTracker);
                        assertEquals(0, GL30C.glGetIntegeri(GL33C.GL_SAMPLER_BINDING, 0));

                        fastTracker.bindSsboBases(0, new int[]{scratchSsboA.id(), scratchSsboB.id()}, 2);
                        fastTracker.bindTextureUnits(0, new int[]{transientTex.id()}, 1);
                        fastTracker.bindSamplers(0, new int[]{samplerB.id()}, 1);
                        assertEquals(scratchSsboA.id(), GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, 0));
                        assertEquals(scratchSsboB.id(), GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, 1));
                        assertEquals(samplerB.id(), GL30C.glGetIntegeri(GL33C.GL_SAMPLER_BINDING, 0));

                        fastGuard.restore(fastTracker);
                        assertEquals(samplerA.id(), GL30C.glGetIntegeri(GL33C.GL_SAMPLER_BINDING, 0));

                        fastGuard.enterKnownVanillaState(fastTracker, 0, 64, 64);
                        assertEquals(0, GL30C.glGetIntegeri(GL33C.GL_SAMPLER_BINDING, 0));
                        fastGuard.restore(fastTracker);
                    } finally {
                        GlDebugLabels.popGroup();
                    }
                }
                assertEquals(errorsBeforeModern, syncMessenger.highOrMediumCount());
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }
}
