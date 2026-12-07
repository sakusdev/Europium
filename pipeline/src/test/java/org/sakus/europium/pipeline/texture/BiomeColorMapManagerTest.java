package org.sakus.europium.pipeline.texture;

import org.sakus.europium.coregl.debug.GlDebugMessenger;
import org.sakus.europium.coregl.dsa.GlFramebuffer;
import org.sakus.europium.coregl.dsa.GlTexture2D;
import org.sakus.europium.coregl.shader.GlShaderCompiler;
import org.sakus.europium.coregl.shader.GlslPreprocessor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class BiomeColorMapManagerTest {

    @Test
    void chunkWrapNegativeCoordinatesDeduplicatedDirtyQueueAndBilinearLookup() throws Exception {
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

            window = GLFW.glfwCreateWindow(64, 64, "iris-biome-map-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (GlDebugMessenger debugMessenger = new GlDebugMessenger(true);
                 BiomeColorMapManager mgr = new BiomeColorMapManager(1024)) {

                assertEquals(1024, mgr.gridBlocksXZ());
                assertEquals(64, mgr.chunkGridSize());
                assertEquals(63, mgr.chunkMask());

                // Negative chunk coordinates & toroidal wrap checks
                assertEquals(1008, mgr.tileOriginX(-1));
                assertEquals(1008, mgr.tileOriginZ(-1));
                assertEquals(0, mgr.tileOriginX(64));
                assertEquals(16, mgr.tileOriginZ(-63));
                assertEquals(mgr.slotIndex(64, -63), mgr.slotIndex(0, 1));

                int[] grass0 = new int[256];
                int[] foliage0 = new int[256];
                Arrays.fill(grass0, 0xFF20E040);
                Arrays.fill(foliage0, 0xFF108020);

                int[] grassNeg = new int[256];
                int[] foliageNeg = new int[256];
                Arrays.fill(grassNeg, 0xFFE04020);
                Arrays.fill(foliageNeg, 0xFF802010);

                // Queue chunk (0,0) twice -> deduplicates to 1 dirty slot
                mgr.queueChunkColorsArgb(0, 0, grass0, foliage0);
                mgr.queueChunkColorsArgb(0, 0, grass0, foliage0);
                mgr.queueChunkColorsArgb(-1, 0, grassNeg, foliageNeg);
                assertEquals(2, mgr.dirtyChunkCount());
                assertEquals(2, mgr.flushDirtyUploads());
                assertEquals(0, mgr.dirtyChunkCount());

                // Sample GPU texture bilinearly:
                // 1) Center of block (8, 8) in chunk (0,0) -> exact grass0 / foliage0
                // 2) Center of block (-8, 8) in chunk (-1,0) -> exact grassNeg / foliageNeg
                // 3) Border x = 0.0 (between block -1 and block 0) -> 50/50 smooth bilinear blend!
                GlShaderCompiler compiler = new GlShaderCompiler(new GlslPreprocessor((c, p) -> null));
                String compSrc = """
                    #version 460 core
                    layout(local_size_x = 1, local_size_y = 1, local_size_z = 1) in;
                    layout(binding = 0) uniform sampler2DArray u_Biome;
                    layout(rgba8, binding = 0) writeonly uniform image2D u_Out;
                    layout(location = 0) uniform vec3 u_WorldXzLayer;
                    void main() {
                        vec2 uv = u_WorldXzLayer.xy / 1024.0;
                        vec4 c = textureLod(u_Biome, vec3(uv, u_WorldXzLayer.z), 0.0);
                        imageStore(u_Out, ivec2(0, 0), c);
                    }
                    """;
                int prog = compiler.compileCompute("biome_sample.comp", compSrc);
                try (GlTexture2D outTex = new GlTexture2D(); GlFramebuffer fbo = new GlFramebuffer()) {
                    outTex.allocateImmutable(1, GL11C.GL_RGBA8, 1, 1);
                    fbo.attachTexture(GL30C.GL_COLOR_ATTACHMENT0, outTex, 0);
                    fbo.assertComplete();

                    // Chunk (0,0) grass
                    int[] c0 = sampleBiome(prog, mgr.textureId(), outTex.id(), fbo.id(), 8.5f, 8.5f, 0.0f);
                    assertArrayEquals(new int[]{0x20, 0xE0, 0x40}, c0);

                    // Chunk (0,0) foliage
                    int[] f0 = sampleBiome(prog, mgr.textureId(), outTex.id(), fbo.id(), 8.5f, 8.5f, 1.0f);
                    assertArrayEquals(new int[]{0x10, 0x80, 0x20}, f0);

                    // Chunk (-1,0) grass via GL_REPEAT wrap
                    int[] cNeg = sampleBiome(prog, mgr.textureId(), outTex.id(), fbo.id(), -8.5f, 8.5f, 0.0f);
                    assertArrayEquals(new int[]{0xE0, 0x40, 0x20}, cNeg);

                    // Exact border x=0.0 between block -1 (0xE0,0x40,0x20) and block 0 (0x20,0xE0,0x40) -> ~(0x80, 0x90, 0x30)
                    int[] cBorder = sampleBiome(prog, mgr.textureId(), outTex.id(), fbo.id(), 0.0f, 8.5f, 0.0f);
                    assertTrue(Math.abs(cBorder[0] - 0x80) <= 2, "Expected ~0x80 R blend, got " + cBorder[0]);
                    assertTrue(Math.abs(cBorder[1] - 0x90) <= 2, "Expected ~0x90 G blend, got " + cBorder[1]);
                    assertTrue(Math.abs(cBorder[2] - 0x30) <= 2, "Expected ~0x30 B blend, got " + cBorder[2]);
                } finally {
                    GL20C.glUseProgram(0);
                    GL20C.glDeleteProgram(prog);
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
    void fiveTapProbeAnd5x5BilinearInterpolationAreExactAtKnotsAndSmoothInside() {
        int[] uniformGrass = new int[25];
        int[] uniformFoliage = new int[25];
        Arrays.fill(uniformGrass, 0xFF33AA44);
        Arrays.fill(uniformFoliage, 0xFF228833);
        assertTrue(BiomeColorMapManager.areFiveTapProbesUniform(uniformGrass, uniformFoliage));

        uniformFoliage[12] = 0xFF991122; // center differs -> triggers 5x5 grid path
        assertFalse(BiomeColorMapManager.areFiveTapProbesUniform(uniformGrass, uniformFoliage));

        // Linearly varying color ramp: R = x * 16, G = 240 - z * 16, B = 64
        int[] grid25 = new int[25];
        int[] coords = BiomeColorMapManager.BIOME_GRID_5X5_COORDS;
        for (int gz = 0; gz < 5; gz++) {
            for (int gx = 0; gx < 5; gx++) {
                int r = coords[gx] * 16;
                int g = 240 - coords[gz] * 16;
                int b = 64;
                grid25[gz * 5 + gx] = 0xFF00_0000 | (r << 16) | (g << 8) | b;
            }
        }
        int[] out256 = new int[256];
        BiomeColorMapManager.interpolateBiomeGrid5x5(grid25, out256);

        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int c = out256[(lz << 4) | lx];
                assertEquals(lx * 16, (c >>> 16) & 0xFF, "R mismatch at (" + lx + "," + lz + ")");
                assertEquals(240 - lz * 16, (c >>> 8) & 0xFF, "G mismatch at (" + lx + "," + lz + ")");
                assertEquals(64, c & 0xFF, "B mismatch at (" + lx + "," + lz + ")");
            }
        }
    }

    private static int[] sampleBiome(
        int prog,
        int biomeTexId,
        int outTexId,
        int fboId,
        float wx,
        float wz,
        float layer
    ) {
        GL20C.glUseProgram(prog);
        GL45C.glBindTextureUnit(0, biomeTexId);
        GL42C.glBindImageTexture(0, outTexId, 0, false, 0, GL15C.GL_WRITE_ONLY, GL11C.GL_RGBA8);
        GL41C.glProgramUniform3f(prog, 0, wx, wz, layer);
        GL43C.glDispatchCompute(1, 1, 1);
        GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);

        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fboId);
        ByteBuffer px = MemoryUtil.memAlloc(4);
        try {
            GL11C.glReadPixels(0, 0, 1, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
            return new int[]{px.get(0) & 0xFF, px.get(1) & 0xFF, px.get(2) & 0xFF};
        } finally {
            MemoryUtil.memFree(px);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, 0);
        }
    }
}
