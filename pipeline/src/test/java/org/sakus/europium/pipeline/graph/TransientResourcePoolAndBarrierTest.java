package org.sakus.europium.pipeline.graph;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TransientResourcePoolAndBarrierTest {

    private static final class CountingResourceBackend implements TransientResourcePool.ResourceBackend {
        int nextTexId = 100;
        int nextFboId = 500;
        int createdTextures;
        int destroyedTextures;
        int invalidatedTextures;
        int createdFbos;
        int configuredFbos;
        int destroyedFbos;

        @Override
        public int createTexture2D(int levels, int internalFormat, int width, int height) {
            createdTextures++;
            return nextTexId++;
        }

        @Override
        public void destroyTexture2D(int textureHandle) {
            destroyedTextures++;
        }

        @Override
        public void invalidateTexture2D(int textureHandle, int levels) {
            invalidatedTextures++;
        }

        @Override
        public int createFramebuffer() {
            createdFbos++;
            return nextFboId++;
        }

        @Override
        public void configureFramebuffer(
            int fboHandle,
            int[] attachmentPoints,
            int[] textureHandles,
            int[] levels,
            int attachmentCount,
            int[] drawBuffers,
            int drawBufferCount
        ) {
            configuredFbos++;
        }

        @Override
        public void destroyFramebuffer(int fboHandle) {
            destroyedFbos++;
        }
    }

    @Test
    void aliasesNonOverlappingTexturesAndSeparatesOverlappingOrMismatchedSpecs() {
        CountingResourceBackend backend = new CountingResourceBackend();
        try (TransientResourcePool pool = new TransientResourcePool(backend)) {
            TransientResourceSpec texA = TransientResourceSpec.texture2D("texA", 1280, 720, GL30C.GL_R11F_G11F_B10F);
            TransientResourceSpec texB = TransientResourceSpec.texture2D("texB", 1280, 720, GL30C.GL_R11F_G11F_B10F);
            TransientResourceSpec texC = TransientResourceSpec.texture2D("texC", 1280, 720, GL30C.GL_R32UI);

            int handleA = pool.acquireTexture(texA);
            assertEquals(1, pool.createdTextureCount());
            assertEquals(1, pool.activeTextureCount());

            // Different format cannot alias even if acquired simultaneously or after release
            int handleC = pool.acquireTexture(texC);
            assertNotEquals(handleA, handleC);
            assertEquals(2, pool.createdTextureCount());

            pool.releaseTexture(texA);
            assertEquals(1, pool.activeTextureCount());

            // Non-overlapping lifetime with identical size & format MUST reuse handleA
            int handleB = pool.acquireTexture(texB);
            assertEquals(handleA, handleB);
            assertEquals(2, pool.createdTextureCount());
            assertEquals(1, pool.reuseHitCount());

            // Overlapping re-acquire of texA while texB is still active MUST allocate a fresh texture
            int handleA2 = pool.acquireTexture(texA);
            assertNotEquals(handleB, handleA2);
            assertEquals(3, pool.createdTextureCount());

            pool.releaseTexture(texA);
            pool.releaseTexture(texB);
            pool.releaseTexture(texC);
            assertEquals(0, pool.activeTextureCount());
        }
        assertEquals(3, backend.destroyedTextures);
    }

    @Test
    void plansMinimalMemoryBarriersAndReturnsZeroWhenUnneeded() {
        RenderGraphPass p2a = new RenderGraphPass("pass2a", Set.of(), Set.of("indirect_buf"), false, 7, 1);
        RenderGraphPass p3a = new RenderGraphPass("pass3a", Set.of("indirect_buf"), Set.of("vbuffer", "depth"), false, 6, 0);
        RenderGraphPass p3b = new RenderGraphPass("pass3b", Set.of(), Set.of("vbuffer", "depth"), false, 7, 0);
        RenderGraphPass p6a = new RenderGraphPass("pass6a", Set.of("vbuffer", "depth"), Set.of("hdr"), false, 6, 4);
        RenderGraphPass p9 = new RenderGraphPass("pass9", Set.of("hdr", "depth"), Set.of("out"), true, 0, 0);
        RenderGraphPass p9ExtraRead = new RenderGraphPass("pass9_read2", Set.of("hdr"), Set.of("out2"), true, 0, 0);

        List<RenderGraphPass> passes = List.of(p2a, p3a, p3b, p6a, p9, p9ExtraRead);
        Map<String, List<ResourceAccess>> accesses = Map.of(
            "pass2a", List.of(ResourceAccess.write("indirect_buf", ResourceAccess.ResourceStage.SSBO)),
            "pass3a", List.of(
                ResourceAccess.read("indirect_buf", ResourceAccess.ResourceStage.INDIRECT_COMMAND),
                ResourceAccess.write("vbuffer", ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write("depth", ResourceAccess.ResourceStage.DEPTH_ATTACHMENT)
            ),
            "pass3b", List.of(
                ResourceAccess.write("vbuffer", ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                ResourceAccess.write("depth", ResourceAccess.ResourceStage.DEPTH_ATTACHMENT)
            ),
            "pass6a", List.of(
                ResourceAccess.read("vbuffer", ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read("depth", ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.write("hdr", ResourceAccess.ResourceStage.IMAGE)
            ),
            "pass9", List.of(
                ResourceAccess.read("hdr", ResourceAccess.ResourceStage.TEXTURE_FETCH),
                ResourceAccess.read("depth", ResourceAccess.ResourceStage.TEXTURE_FETCH)
            ),
            "pass9_read2", List.of(
                ResourceAccess.read("hdr", ResourceAccess.ResourceStage.TEXTURE_FETCH)
            )
        );

        int[] barriers = BarrierPlanner.planBarriers(passes, accesses);
        assertEquals(6, barriers.length);
        assertEquals(0, barriers[0]); // first pass
        assertEquals(GL42C.GL_COMMAND_BARRIER_BIT, barriers[1]); // SSBO -> INDIRECT_COMMAND
        assertEquals(0, barriers[2]); // COLOR/DEPTH -> COLOR/DEPTH is ROP-coherent
        assertEquals(0, barriers[3]); // COLOR/DEPTH -> TEXTURE_FETCH is ROP-coherent
        assertEquals(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT, barriers[4]); // IMAGE -> TEXTURE_FETCH
        assertEquals(0, barriers[5]); // Already synchronized for TEXTURE_FETCH
    }

    @Test
    void executorReusesPooledResourcesAcrossFramesWithZeroWarmupAllocations() {
        CountingResourceBackend backend = new CountingResourceBackend();
        List<Integer> emittedBarriers = new ArrayList<>();

        try (TransientResourcePool pool = new TransientResourcePool(backend)) {
            RenderGraphExecutor executor = new RenderGraphExecutor(pool, emittedBarriers::add);
            executor
                .declareResource(TransientResourceSpec.texture2D("scratch0", 640, 360, GL30C.GL_R11F_G11F_B10F))
                .declareResource(TransientResourceSpec.texture2D("vbuf", 640, 360, GL30C.GL_R32UI))
                .declareResource(TransientResourceSpec.texture2D("depth", 640, 360, GL30C.GL_DEPTH_COMPONENT32F))
                .declareResource(TransientResourceSpec.fbo(
                    "vbuf_fbo",
                    640,
                    360,
                    List.of(
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_COLOR_ATTACHMENT0, "vbuf"),
                        new TransientResourceSpec.AttachmentSpec(GL30C.GL_DEPTH_ATTACHMENT, "depth")
                    )
                ))
                .declareResource(TransientResourceSpec.texture2D("hdr", 640, 360, GL30C.GL_R11F_G11F_B10F));

            RenderGraphDag dag = new RenderGraphDag()
                .addPass(new RenderGraphPass("p1_pre", Set.of(), Set.of("scratch0"), false))
                .addPass(new RenderGraphPass("p2_vbuf", Set.of("scratch0"), Set.of("vbuf", "depth", "vbuf_fbo"), false))
                .addPass(new RenderGraphPass("p3_resolve", Set.of("vbuf", "depth"), Set.of("hdr"), false))
                .addPass(new RenderGraphPass("p4_comp", Set.of("hdr"), Set.of("sink"), true));

            executor.registerPass(
                "p1_pre",
                List.of(ResourceAccess.write("scratch0", ResourceAccess.ResourceStage.IMAGE)),
                ctx -> assertTrue(ctx.resourceHandle("scratch0") >= 100)
            );
            executor.registerPass(
                "p2_vbuf",
                List.of(
                    ResourceAccess.read("scratch0", ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write("vbuf", ResourceAccess.ResourceStage.COLOR_ATTACHMENT),
                    ResourceAccess.write("depth", ResourceAccess.ResourceStage.DEPTH_ATTACHMENT),
                    ResourceAccess.write("vbuf_fbo", ResourceAccess.ResourceStage.COLOR_ATTACHMENT)
                ),
                ctx -> assertTrue(ctx.resourceHandle("vbuf_fbo") >= 500)
            );
            executor.registerPass(
                "p3_resolve",
                List.of(
                    ResourceAccess.read("vbuf", ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.read("depth", ResourceAccess.ResourceStage.TEXTURE_FETCH),
                    ResourceAccess.write("hdr", ResourceAccess.ResourceStage.IMAGE)
                ),
                ctx -> assertTrue(ctx.resourceHandle("hdr") >= 100)
            );
            executor.registerPass(
                "p4_comp",
                List.of(ResourceAccess.read("hdr", ResourceAccess.ResourceStage.TEXTURE_FETCH)),
                ctx -> assertTrue(ctx.resourceHandle("hdr") >= 100)
            );

            executor.compile(dag, Set.of("sink"));
            // Frame 0 (warmup): scratch0 is released after p2_vbuf, so p3_resolve aliases hdr onto scratch0's texture!
            executor.executeFrame(null);

            assertEquals(3, backend.createdTextures); // scratch0/hdr (aliased!), vbuf, depth
            assertEquals(1, backend.createdFbos);
            assertEquals(1, backend.configuredFbos);
            assertEquals(List.of(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT, GL42C.GL_TEXTURE_FETCH_BARRIER_BIT), emittedBarriers);

            // Frame 1 & 2: zero new GL textures/FBOs created and FBO does not even reconfigure!
            emittedBarriers.clear();
            executor.executeFrame(null);
            executor.executeFrame(null);

            assertEquals(3, backend.createdTextures);
            assertEquals(1, backend.createdFbos);
            assertEquals(1, backend.configuredFbos);
            assertEquals(0, pool.activeTextureCount());
            assertEquals(0, pool.activeFramebufferCount());
            assertTrue(pool.reuseHitCount() >= 6);
            assertEquals(4, emittedBarriers.size());
        }
        assertEquals(3, backend.destroyedTextures);
        assertEquals(1, backend.destroyedFbos);
    }

    @Test
    void ssboToSsboInsertsStorageBarrier() {
        RenderGraphPass writer = new RenderGraphPass("w", Set.of(), Set.of("buf"), false);
        RenderGraphPass reader = new RenderGraphPass("r", Set.of("buf"), Set.of("out"), true);
        int[] barriers = BarrierPlanner.planBarriers(
            List.of(writer, reader),
            Map.of(
                "w", List.of(ResourceAccess.write("buf", ResourceAccess.ResourceStage.SSBO)),
                "r", List.of(ResourceAccess.read("buf", ResourceAccess.ResourceStage.SSBO))
            )
        );
        assertEquals(0, barriers[0]);
        assertEquals(GL43C.GL_SHADER_STORAGE_BARRIER_BIT, barriers[1]);
    }

    @Test
    void invalidatesTransientTexturesOnReleaseAndRespectsDisableFlag() {
        CountingResourceBackend backend = new CountingResourceBackend();
        try (TransientResourcePool pool = new TransientResourcePool(backend)) {
            TransientResourceSpec texSpec = TransientResourceSpec.texture2D("vbuf", 320, 180, GL30C.GL_R32UI);
            pool.acquireTexture(texSpec);
            pool.releaseTexture(texSpec);
            assertEquals(1, backend.invalidatedTextures);
            assertEquals(1L, pool.invalidatedTextureCount());

            pool.setInvalidateOnRelease(false);
            assertFalse(pool.isInvalidateOnRelease());
            pool.acquireTexture(texSpec);
            pool.releaseTexture(texSpec);
            assertEquals(1, backend.invalidatedTextures);
            assertEquals(1L, pool.invalidatedTextureCount());
        }
    }
}
