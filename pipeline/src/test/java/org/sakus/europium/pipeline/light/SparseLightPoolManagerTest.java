package org.sakus.europium.pipeline.light;

import org.sakus.europium.coregl.buffer.ExplicitFlushRingBuffer;
import org.sakus.europium.coregl.buffer.StagingDmaTransfer;
import org.sakus.europium.coregl.debug.GlDebugMessenger;
import org.sakus.europium.coregl.dsa.GlBuffer;
import org.sakus.europium.coregl.layout.SectionInfoLayout;
import org.sakus.europium.pipeline.section.SectionTableManager;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class SparseLightPoolManagerTest {

    @Test
    void uniformZeroPageAllocationAndPagedUniformTransitionsFreePages() {
        try (
            SectionTableManager st = new SectionTableManager(64, 8, 8, 8);
            SparseLightPoolManager pool = new SparseLightPoolManager(st, 8, 4)
        ) {
            st.setUnloadListener(pool::onSectionUnloaded);
            int secId = st.loadSection(1, 2, 3, SectionInfoLayout.encodeUniformLightEntry(15, 0));

            byte[] uniform12_3 = makeUniformLight(12, 3);
            pool.updateSectionLight(secId, uniform12_3, 1, 2, 3);
            assertEquals(0, pool.allocatedLightPages());
            assertEquals(-1, pool.pageIndexForSection(secId));
            assertFalse(SectionInfoLayout.isPageAllocated(st.lightEntry(secId)));
            assertEquals(12, SectionInfoLayout.decodeSkyLight(st.lightEntry(secId)));
            assertEquals(3, SectionInfoLayout.decodeBlockLight(st.lightEntry(secId)));

            // Non-uniform allocates 1 page
            byte[] nonUniform = makeUniformLight(12, 3);
            nonUniform[SectionInfoLayout.voxelIndex(5, 6, 7)] = SectionInfoLayout.packLightByte(4, 15);
            pool.updateSectionLight(secId, nonUniform, 1, 2, 3);
            assertEquals(1, pool.allocatedLightPages());
            int pageIdx = pool.pageIndexForSection(secId);
            assertEquals(0, pageIdx);
            assertTrue(SectionInfoLayout.isPageAllocated(st.lightEntry(secId)));
            assertEquals(0, SectionInfoLayout.decodePageIndex(st.lightEntry(secId)));
            assertEquals(SectionInfoLayout.packLightByte(4, 15), pool.readHostMirrorByte(pageIdx, 5, 6, 7));

            // Transition back to uniform frees the page
            pool.updateSectionLight(secId, makeUniformLight(0, 0), 1, 2, 3);
            assertEquals(0, pool.allocatedLightPages());
            assertEquals(-1, pool.pageIndexForSection(secId));
            assertFalse(SectionInfoLayout.isPageAllocated(st.lightEntry(secId)));
            assertEquals(0, SectionInfoLayout.decodeSkyLight(st.lightEntry(secId)));
            assertEquals(0, SectionInfoLayout.decodeBlockLight(st.lightEntry(secId)));

            // Re-allocating non-uniform reuses freed page 0
            pool.updateSectionLight(secId, nonUniform, 1, 2, 3);
            assertEquals(1, pool.allocatedLightPages());
            assertEquals(0, pool.pageIndexForSection(secId));
        }
    }

    @Test
    void poolExhaustionEvictsFarthestLoadedSectionToAverageUniformEntry() {
        try (
            SectionTableManager st = new SectionTableManager(64, 32, 16, 32);
            SparseLightPoolManager pool = new SparseLightPoolManager(st, 3, 2)
        ) {
            st.setUnloadListener(pool::onSectionUnloaded);
            int camSecX = 0;
            int camSecY = 4;
            int camSecZ = 0;

            int nearSec = st.loadSection(1, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
            int midSec = st.loadSection(3, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
            int farSec = st.loadSection(12, 4, -8, SectionInfoLayout.encodeUniformLightEntry(15, 0));
            int reqSec = st.loadSection(0, 4, 1, SectionInfoLayout.encodeUniformLightEntry(15, 0));

            byte[] mixedNear = makeHalfAndHalfLight(15, 0, 10, 4);
            byte[] mixedMid = makeHalfAndHalfLight(14, 2, 6, 8);
            // Average of (sky=12, block=4) and (sky=4, block=12) across 4096 voxels = (sky=8, block=8)
            byte[] mixedFar = makeHalfAndHalfLight(12, 4, 4, 12);
            byte[] mixedReq = makeHalfAndHalfLight(15, 15, 0, 0);

            pool.updateSectionLight(nearSec, mixedNear, camSecX, camSecY, camSecZ);
            pool.updateSectionLight(midSec, mixedMid, camSecX, camSecY, camSecZ);
            assertEquals(2, pool.capacityLightPages());

            // 3rd non-uniform section grows capacity from 2 -> 3 (maxLightPages = 3) with 0 evictions
            pool.updateSectionLight(farSec, mixedFar, camSecX, camSecY, camSecZ);
            assertEquals(3, pool.capacityLightPages());
            assertEquals(3, pool.allocatedLightPages());
            assertEquals(0L, pool.lightEvictionCount());
            int farHeldPage = pool.pageIndexForSection(farSec);
            assertTrue(farHeldPage >= 0);

            // 4th non-uniform section exceeds maxLightPages=3 -> MUST evict farSec to uniform (8, 8)
            pool.updateSectionLight(reqSec, mixedReq, camSecX, camSecY, camSecZ);
            assertEquals(1L, pool.lightEvictionCount());
            assertEquals(3, pool.allocatedLightPages());
            assertEquals(-1, pool.pageIndexForSection(farSec));
            assertEquals(farHeldPage, pool.pageIndexForSection(reqSec));
            assertTrue(pool.pageIndexForSection(nearSec) >= 0);
            assertTrue(pool.pageIndexForSection(midSec) >= 0);

            int evictedEntry = st.lightEntry(farSec);
            assertFalse(SectionInfoLayout.isPageAllocated(evictedEntry));
            assertEquals(8, SectionInfoLayout.decodeSkyLight(evictedEntry));
            assertEquals(8, SectionInfoLayout.decodeBlockLight(evictedEntry));
        }
    }

    @Test
    void sectionUnloadAndRingWrapEvictionFreeLightPagesAndMarkGridDirty() {
        try (
            SectionTableManager st = new SectionTableManager(16, 4, 4, 4);
            SparseLightPoolManager pool = new SparseLightPoolManager(st, 8, 4)
        ) {
            st.setUnloadListener(pool::onSectionUnloaded);

            int secA = st.loadSection(0, 0, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
            assertEquals(1, st.dirtyGridCount());
            assertEquals(secA, st.gridCellSectionId(st.gridCellIndex(0, 0, 0)));
            st.clearDirtyGridCellsForReset();

            byte[] nonUniform = makeHalfAndHalfLight(15, 0, 3, 12);
            pool.updateSectionLight(secA, nonUniform, 0, 0, 0);
            assertEquals(1, pool.allocatedLightPages());

            // Explicit unload frees page AND marks grid cell dirty with 0
            assertTrue(st.unloadSection(0, 0, 0));
            assertEquals(0, pool.allocatedLightPages());
            assertEquals(1, st.dirtyGridCount());
            assertEquals(SectionTableManager.UNLOADED_SECTION_ID, st.gridCellSectionId(st.gridCellIndex(0, 0, 0)));

            // Ring-wrap collision frees the wrapped section's light page cleanly
            int secWrappedOld = st.loadSection(-3, 0, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));
            pool.updateSectionLight(secWrappedOld, nonUniform, 0, 0, 0);
            assertEquals(1, pool.allocatedLightPages());

            // (1, 0, 0) wraps onto (-3 & 3 = 1, 0, 0)
            int secWrappedNew = st.loadSection(1, 0, 0, SectionInfoLayout.encodeUniformLightEntry(7, 2));
            assertEquals(0, pool.allocatedLightPages());
            assertEquals(secWrappedNew, st.gridCellSectionId(st.gridCellIndex(1, 0, 0)));
        }
    }

    @Test
    void partialVoxelUpdateUploadsOnlyFourBytesWithoutSectionReuploadAndFreesWhenUniform() {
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

            window = GLFW.glfwCreateWindow(64, 64, "sparse-light-partial-dma-test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "OpenGL 4.6 Core context unavailable in this environment");

            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();

            try (
                GlDebugMessenger debug = new GlDebugMessenger(true);
                SectionTableManager st = new SectionTableManager(32, 4, 4, 4);
                SparseLightPoolManager pool = new SparseLightPoolManager(st, 8, 4);
                ExplicitFlushRingBuffer staging = new ExplicitFlushRingBuffer(64 * 1024L);
                GlBuffer gpuLightBuf = new GlBuffer()
            ) {
                st.setUnloadListener(pool::onSectionUnloaded);
                gpuLightBuf.allocateImmutable(pool.bufferBytes(), 0);
                StagingDmaTransfer dma = new StagingDmaTransfer(staging);

                int secId = st.loadSection(0, 4, 0, SectionInfoLayout.encodeUniformLightEntry(15, 0));

                // 1. Uniform -> Paged via single voxel update (uploads 4096B page)
                staging.beginFrame();
                pool.updateVoxelLight(secId, 2, 3, 4, 5, 11, 0, 4, 0);
                assertEquals(1, pool.allocatedLightPages());
                assertEquals(4096L, pool.requiredDirtyStagingBytes());
                long bytesFull = pool.queueDirtyUploads(staging, dma, gpuLightBuf);
                assertEquals(4096L, bytesFull);
                dma.executePrologueCopies();
                staging.endFrame();

                // 2. Second voxel update on already-paged section queues ONLY 4 bytes (single uint word)
                staging.beginFrame();
                pool.updateVoxelLight(secId, 8, 9, 10, 1, 14, 0, 4, 0);
                assertEquals(4L, pool.requiredDirtyStagingBytes());
                long bytesPartial = pool.queueDirtyUploads(staging, dma, gpuLightBuf);
                assertEquals(4L, bytesPartial);
                dma.executePrologueCopies();
                staging.endFrame();
                GL45C.glFinish();

                int pageIdx = pool.pageIndexForSection(secId);
                int vIdx = SectionInfoLayout.voxelIndex(8, 9, 10);
                int wordIdx = vIdx >>> 2;
                ByteBuffer readback = MemoryUtil.memAlloc(4);
                try {
                    GL45C.glGetNamedBufferSubData(
                        gpuLightBuf.id(),
                        (long) pageIdx * SparseLightPoolManager.PAGE_BYTES + (long) wordIdx * 4L,
                        readback
                    );
                    byte gpuByte = readback.get(vIdx & 3);
                    assertEquals(SectionInfoLayout.packLightByte(1, 14), gpuByte);
                } finally {
                    MemoryUtil.memFree(readback);
                }

                // 3. Reverting both voxels back to (15, 0) frees the page automatically
                pool.updateVoxelLight(secId, 2, 3, 4, 15, 0, 0, 4, 0);
                assertEquals(1, pool.allocatedLightPages());
                pool.updateVoxelLight(secId, 8, 9, 10, 15, 0, 0, 4, 0);
                assertEquals(0, pool.allocatedLightPages());
                assertFalse(SectionInfoLayout.isPageAllocated(st.lightEntry(secId)));

                assertEquals(0, debug.highOrMediumCount());
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
            errorCallback.free();
        }
    }

    private static byte[] makeUniformLight(int sky, int block) {
        byte[] out = new byte[SparseLightPoolManager.PAGE_VOXELS];
        Arrays.fill(out, SectionInfoLayout.packLightByte(sky, block));
        return out;
    }

    private static byte[] makeHalfAndHalfLight(int skyA, int blockA, int skyB, int blockB) {
        byte[] out = new byte[SparseLightPoolManager.PAGE_VOXELS];
        byte a = SectionInfoLayout.packLightByte(skyA, blockA);
        byte b = SectionInfoLayout.packLightByte(skyB, blockB);
        Arrays.fill(out, 0, 2048, a);
        Arrays.fill(out, 2048, 4096, b);
        return out;
    }
}
