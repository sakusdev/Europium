package org.sakus.europium.pipeline.layer2;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Layer2MeshletTest {
    @Test
    void builds128TriangleMeshletsWithBoundingSpheresAndConservativeNormalCones() {
        try (Layer2InstanceManager mgr = new Layer2InstanceManager(1024, 32)) {
            int triCount = 200; // Splits into 128 + 72 triangles -> 2 meshlets
            int vertCount = triCount * 3;
            float[] data = new float[vertCount * 8];
            for (int t = 0; t < triCount; t++) {
                float ox = (t % 16) * 0.2f;
                float oy = (t / 16) * 0.2f;
                // Three vertices facing +Z
                setVert(data, t * 3, ox, oy, 1.0f, 0f, 0f, 0f, 0f, 1f);
                setVert(data, t * 3 + 1, ox + 0.1f, oy, 1.0f, 1f, 0f, 0f, 0f, 1f);
                setVert(data, t * 3 + 2, ox, oy + 0.1f, 1.0f, 0f, 1f, 0f, 0f, 1f);
            }
            Layer2InstanceManager.BakedModelHandle handle = mgr.registerBakedTriangles(data, vertCount);
            assertEquals(vertCount, handle.vertexCount());
            assertEquals(2, handle.meshletCount(), "200 tris must split at 128-tri boundary into 2 meshlets");

            long m0 = mgr.meshletPtrForTest();
            float r0 = MemoryUtil.memGetFloat(m0 + 12L);
            float axZ = MemoryUtil.memGetFloat(m0 + 24L);
            float cutoff = MemoryUtil.memGetFloat(m0 + 28L);
            assertTrue(r0 > 0.5f && r0 < 5.0f, "Expected realistic meshlet radius, got " + r0);
            assertTrue(axZ > 0.99f, "Expected +Z cone axis, got " + axZ);
            assertTrue(cutoff < 0.05f, "Coplanar triangles should have tight normal cone cutoff, got " + cutoff);
        }
    }

    private static void setVert(
        float[] dst, int v,
        float x, float y, float z, float u, float vCoord, float nx, float ny, float nz
    ) {
        int b = v * 8;
        dst[b] = x;
        dst[b + 1] = y;
        dst[b + 2] = z;
        dst[b + 3] = u;
        dst[b + 4] = nx;
        dst[b + 5] = ny;
        dst[b + 6] = nz;
        dst[b + 7] = vCoord;
    }
}
