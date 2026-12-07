package org.sakus.europium.pipeline.texture;

import org.sakus.europium.coregl.GlCapabilityLimits;
import org.sakus.europium.coregl.debug.GlDebugMessenger;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.dsa.GlFramebuffer;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.sakus.europium.coregl.dsa.GlVertexArray;
import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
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
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TextureArrayBucketManagerTest {

    @Test
    void bucketRoutingHandlesPowerOfTwoAndLegacyFallbacks() {
        assertEquals(0, TextureArrayBucketManager.selectBucket(16, 16));
        assertEquals(1, TextureArrayBucketManager.selectBucket(32, 32));
        assertEquals(2, TextureArrayBucketManager.selectBucket(64, 64));
        assertEquals(3, TextureArrayBucketManager.selectBucket(128, 128));
        assertEquals(4, TextureArrayBucketManager.selectBucket(256, 256));

        // Non-square, <16, >256, or non-POT must return -1 -> BUCKET_LEGACY_ATLAS fallback
        assertEquals(-1, TextureArrayBucketManager.selectBucket(16, 32));
        assertEquals(-1, TextureArrayBucketManager.selectBucket(64, 32));
        assertEquals(-1, TextureArrayBucketManager.selectBucket(8, 8));
        assertEquals(-1, TextureArrayBucketManager.selectBucket(24, 24));
        assertEquals(-1, TextureArrayBucketManager.selectBucket(512, 512));
        assertEquals(-1, TextureArrayBucketManager.selectBucket(0, 16));
    }

    @Test
    void pixelProtectionBcCompressionContiguousAnimLayersReloadAndComputeUnitLimits() throws Exception {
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

            window = GLFW.glfwCreateWindow(64, 64, "iris-texarray-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true)) {
                GlCapabilityLimits limits = GlCapabilityLimits.queryFromCurrentContext();
                assertTrue(limits.validate().passed());
                assertTrue(limits.maxComputeTextureImageUnits() >= 16);

                try (TextureArrayBucketManager mgr = new TextureArrayBucketManager(256, 4)) {
                    // 1. Default pixel protection: 16x16 & 32x32 stay GL_RGBA8 uncompressed
                    int b0 = TextureArrayBucketManager.selectBucket(16, 16);
                    int b1 = TextureArrayBucketManager.selectBucket(32, 32);
                    int b2 = TextureArrayBucketManager.selectBucket(64, 64);

                    int animBase = mgr.allocateLayers(b0, 3);
                    assertEquals(0, animBase);
                    assertEquals(3, mgr.usedLayerCount(b0));
                    assertFalse(mgr.isBucketCompressed(b0));

                    ByteBuffer px16 = makeSolidRgba(16, 16, 200, 40, 20, 255);
                    try {
                        mgr.uploadLayerRgba8(b0, animBase, px16, false);
                        px16.rewind();
                        mgr.uploadLayerRgba8(b0, animBase + 1, px16, false);
                        px16.rewind();
                        mgr.uploadLayerRgba8(b0, animBase + 2, px16, true);
                    } finally {
                        MemoryUtil.memFree(px16);
                    }

                    int b1Base = mgr.allocateLayers(b1, 1);
                    assertEquals(0, b1Base);
                    assertFalse(mgr.isBucketCompressed(b1));
                    ByteBuffer px32 = makeSolidRgba(32, 32, 40, 200, 60, 255);
                    try {
                        mgr.uploadLayerRgba8(b1, b1Base, px32, true);
                    } finally {
                        MemoryUtil.memFree(px32);
                    }

                    // Test growing bucket beyond initial 4 layers via glCopyImageSubData
                    int extraLayer = mgr.allocateLayers(b0, 4);
                    assertEquals(3, extraLayer);
                    assertTrue(mgr.allocatedLayerCapacity(b0) >= 7);

                    // 2. 64x64+ uses BC7 compute compression when BPTC is supported
                    int b2Layer = mgr.allocateLayers(b2, 1);
                    assertEquals(0, b2Layer);
                    ByteBuffer px64 = makeGradientRgba(64, 64);
                    try {
                        mgr.uploadLayerRgba8(b2, b2Layer, px64, true);
                    } finally {
                        MemoryUtil.memFree(px64);
                    }
                    if (mgr.isBptcSupported()) {
                        assertTrue(mgr.isBucketCompressed(b2), "64x64 bucket must use BC7 when BPTC is supported");
                        // Sample layer 0 of compressed 64x64 bucket and verify decoded RGB/A matches input closely
                        verifySampledArrayPixel(mgr.bucketTextureId(b2), 0, 0.5f, 0.5f, 128, 128, 255, 255, 8);
                    } else {
                        assertFalse(mgr.isBucketCompressed(b2));
                    }

                    // 3. Exercise BC5 (mode 1) and BC4 (mode 2) compute compressor paths
                    try (
                        GlTexture2D src64 = new GlTexture2D();
                        GlBuffer outBc5 = new GlBuffer();
                        GlBuffer outBc4 = new GlBuffer()
                    ) {
                        src64.allocateImmutable(1, GL11C.GL_RGBA8, 64, 64);
                        ByteBuffer grad = makeGradientRgba(64, 64);
                        try {
                            src64.uploadSubImage(0, 0, 0, 64, 64, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, grad);
                        } finally {
                            MemoryUtil.memFree(grad);
                        }
                        outBc5.allocateImmutable(16L * 16L * 16L, 0);
                        outBc4.allocateImmutable(16L * 16L * 8L, 0);
                        mgr.compressTextureToBuffer(src64, 0, TextureArrayBucketManager.BC_MODE_BC5, outBc5);
                        mgr.compressTextureToBuffer(src64, 0, TextureArrayBucketManager.BC_MODE_BC4, outBc4);
                    }

                    // 4. Clean F3+T reload + bc7AllRes toggle
                    mgr.resetForReload();
                    for (int b = 0; b < TextureArrayBucketManager.BUCKET_COUNT; b++) {
                        assertEquals(0, mgr.usedLayerCount(b));
                        assertEquals(0, mgr.allocatedLayerCapacity(b));
                    }
                    mgr.setBc7AllRes(true);
                    int reloadedLayer = mgr.allocateLayers(b0, 1);
                    assertEquals(0, reloadedLayer);
                    if (mgr.isBptcSupported()) {
                        assertTrue(mgr.isBucketCompressed(b0), "bc7AllRes=true must compress 16x16 bucket");
                    }

                    // 5. Compile ALL resolve_mvp.comp variants on live GL 4.6 and verify <= 16 compute units
                    verifyResolveVariantsCompileUnderLimit();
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

    private static void verifyResolveVariantsCompileUnderLimit() throws IOException {
        ClassLoader cl = TextureArrayBucketManagerTest.class.getClassLoader();
        GlslPreprocessor pre = new GlslPreprocessor((cur, inc) -> {
            String norm = inc.replace('\\', '/');
            String path = norm.startsWith("shaders/") ? norm : "shaders/" + norm;
            try (InputStream in = cl.getResourceAsStream(path)) {
                if (in == null) {
                    return null;
                }
                return new GlslPreprocessor.ResolvedInclude(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        });
        GlShaderCompiler compiler = new GlShaderCompiler(pre);
        String resolveSrc;
        try (InputStream in = cl.getResourceAsStream("shaders/resolve/resolve_mvp.comp")) {
            assertNotNull(in);
            resolveSrc = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        int defaultProg = compiler.compileCompute("shaders/resolve/resolve_mvp.comp", resolveSrc);
        int tileMultiProg = compiler.compileCompute(
            "shaders/resolve/resolve_mvp.comp", resolveSrc, Map.of("USE_TILE_LIST", "1"), false
        );
        int[] singleProgs = new int[5];
        for (int b = 0; b < 5; b++) {
            singleProgs[b] = compiler.compileCompute(
                "shaders/resolve/resolve_mvp.comp",
                resolveSrc,
                Map.of("SINGLE_BUCKET_ID", String.valueOf(b), "USE_TILE_LIST", "1"),
                false
            );
        }
        try {
            assertTrue(defaultProg > 0);
            assertTrue(tileMultiProg > 0);
            assertTrue(countActiveTextureAndImageUnits(defaultProg) <= 16);
            assertTrue(countActiveTextureAndImageUnits(tileMultiProg) <= 16);
            for (int b = 0; b < 5; b++) {
                assertTrue(singleProgs[b] > 0);
                assertTrue(countActiveTextureAndImageUnits(singleProgs[b]) <= 16);
            }
        } finally {
            GL20C.glDeleteProgram(defaultProg);
            GL20C.glDeleteProgram(tileMultiProg);
            for (int prog : singleProgs) {
                GL20C.glDeleteProgram(prog);
            }
        }
    }

    private static int countActiveTextureAndImageUnits(int program) {
        int activeUniforms = GL20C.glGetProgrami(program, GL20C.GL_ACTIVE_UNIFORMS);
        int count = 0;
        IntBuffer sizeBuf = MemoryUtil.memAllocInt(1);
        IntBuffer typeBuf = MemoryUtil.memAllocInt(1);
        try {
            for (int i = 0; i < activeUniforms; i++) {
                String name = GL20C.glGetActiveUniform(program, i, sizeBuf, typeBuf);
                int type = typeBuf.get(0);
                if (name != null && (type == GL20C.GL_SAMPLER_2D
                    || type == GL30C.GL_SAMPLER_2D_ARRAY
                    || type == GL30C.GL_UNSIGNED_INT_SAMPLER_2D
                    || type == GL42C.GL_IMAGE_2D)) {
                    count++;
                }
            }
        } finally {
            MemoryUtil.memFree(sizeBuf);
            MemoryUtil.memFree(typeBuf);
        }
        return count;
    }

    private static void verifySampledArrayPixel(
        int arrayTexId,
        int layer,
        float u,
        float v,
        int expR,
        int expG,
        int expB,
        int expA,
        int tolerance
    ) throws IOException {
        GlShaderCompiler compiler = new GlShaderCompiler(new GlslPreprocessor((c, p) -> null));
        String compSrc = """
            #version 460 core
            layout(local_size_x = 1, local_size_y = 1, local_size_z = 1) in;
            layout(binding = 0) uniform sampler2DArray u_Arr;
            layout(rgba8, binding = 0) writeonly uniform image2D u_Out;
            layout(location = 0) uniform vec3 u_Uvw;
            void main() {
                vec4 c = textureLod(u_Arr, u_Uvw, 0.0);
                imageStore(u_Out, ivec2(0, 0), c);
            }
            """;
        int prog = compiler.compileCompute("bc7_verify.comp", compSrc);
        try (GlTexture2D outTex = new GlTexture2D(); GlFramebuffer fbo = new GlFramebuffer()) {
            outTex.allocateImmutable(1, GL11C.GL_RGBA8, 1, 1);
            GL20C.glUseProgram(prog);
            GL45C.glBindTextureUnit(0, arrayTexId);
            GL42C.glBindImageTexture(0, outTex.id(), 0, false, 0, GL15C.GL_WRITE_ONLY, GL11C.GL_RGBA8);
            GL41C.glProgramUniform3f(prog, 0, u, v, (float) layer);
            GL43C.glDispatchCompute(1, 1, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);

            fbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, outTex, 0);
            fbo.assertComplete();
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fbo.id());
            ByteBuffer px = MemoryUtil.memAlloc(4);
            try {
                GL11C.glReadPixels(0, 0, 1, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
                int r = px.get(0) & 0xFF;
                int g = px.get(1) & 0xFF;
                int b = px.get(2) & 0xFF;
                int a = px.get(3) & 0xFF;
                assertTrue(Math.abs(r - expR) <= tolerance, "R mismatch: got " + r + " vs " + expR);
                assertTrue(Math.abs(g - expG) <= tolerance, "G mismatch: got " + g + " vs " + expG);
                assertTrue(Math.abs(b - expB) <= tolerance, "B mismatch: got " + b + " vs " + expB);
                assertTrue(Math.abs(a - expA) <= tolerance, "A mismatch: got " + a + " vs " + expA);
            } finally {
                MemoryUtil.memFree(px);
                GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);
            }
        } finally {
            GL20C.glUseProgram(0);
            GL20C.glDeleteProgram(prog);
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

    private static ByteBuffer makeGradientRgba(int w, int h) {
        ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = Math.round((x + 0.5f) / w * 255.0f);
                int g = Math.round((y + 0.5f) / h * 255.0f);
                buf.put((byte) r).put((byte) g).put((byte) 255).put((byte) 255);
            }
        }
        buf.flip();
        return buf;
    }
}
