package org.sakus.europium.pipeline.mvp;

import org.sakus.europium.coregl.layout.TranslucentQuadLayout;
import org.sakus.europium.pipeline.compat.ModCompatHook;
import org.sakus.europium.pipeline.layer3.DynamicVertexRing;
import org.sakus.europium.pipeline.particles.GpuParticleSystem;
import org.sakus.europium.pipeline.translucent.TranslucentPassManager;
import org.sakus.europium.pipeline.ui.DirtyGuiCache;
import org.sakus.europium.pipeline.ui.MsdfTextBatchRenderer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Phase4ManagersTest {
    @Test
    void translucentBucketsParticlesMsdfDirtyGuiAndModCompatWork() {
        try (
            TranslucentPassManager tpm = new TranslucentPassManager(64, 64);
            DynamicVertexRing l3Ring = new DynamicVertexRing(64);
            GpuParticleSystem particles = new GpuParticleSystem(512);
            MsdfTextBatchRenderer msdf = new MsdfTextBatchRenderer(64)
        ) {
            long qPtr = MemoryUtil.nmemAlloc(TranslucentQuadLayout.SIZE_BYTES);
            try {
                TranslucentQuadLayout.write(
                    qPtr,
                    1f, 2f, 3f, 1f, 0f, 0f, 0f, 0f, 1f,
                    5, 0.9f, 0.9f, 0.9f, 0.9f, 0.1f, 0.0f,
                    0f, 0f, 1f, 1f,
                    1, TranslucentQuadLayout.FLAG_IS_FLUID | TranslucentQuadLayout.FLAG_IS_WATER
                );
                tpm.addSectionQuads(1, TranslucentPassManager.BUCKET_WATER_SSR, qPtr, 1);
                tpm.addSectionQuads(1, TranslucentPassManager.BUCKET_OIT_TRANSLUCENT, qPtr, 1);
                assertEquals(2, tpm.countQuads());
                assertEquals(1, tpm.bucketCount(TranslucentPassManager.BUCKET_WATER_SSR));
                tpm.removeSection(1);
                assertEquals(0, tpm.countQuads());
            } finally {
                MemoryUtil.nmemFree(qPtr);
            }

            l3Ring.beginFrame();
            l3Ring.appendTriangleCamRel(
                0f, 0f, -2f, 0f, 0f,
                1f, 0f, -2f, 1f, 0f,
                0f, 1f, -2f, 0f, 1f,
                0, 0xFFFFFFFF, 0xF000F0, 0f, 0f, 1f
            );
            assertEquals(3, l3Ring.vertexCount());

            particles.emitParticle(0f, 1f, -4f, 0f, 2f, 0f, 1.5f, 1, 0xFFFFFFFF, 0xF0, GpuParticleSystem.FLAG_GRAVITY);
            assertEquals(1, particles.pendingSpawnCount());

            msdf.beginFrame();
            msdf.addGlyph(10f, 20f, 8f, 12f, 0f, 0f, 0.25f, 0.25f, 0xFFFFFFFF, 0);
            assertEquals(1, msdf.glyphCount());

            DirtyGuiCache gui = new DirtyGuiCache();
            long hash = DirtyGuiCache.mixStateHash(1L, 2L, 3L, 4L);
            assertTrue(gui.needsRedraw(1280, 720, hash));
            assertFalse(gui.needsRedraw(1280, 720, hash));
            assertEquals(1L, gui.hitCount());

            ModCompatHook compat = new ModCompatHook();
            assertEquals(ModCompatHook.CompatBehavior.DISABLE_CLIPMAP_LOD, compat.behaviorForMod("distanthorizons"));
            assertEquals(ModCompatHook.CompatBehavior.LAYER2_PROMOTED, compat.behaviorForMod("flywheel"));
        }
    }
}
