package org.sakus.europium.bridge.meshing;

import org.sakus.europium.coregl.layout.TranslucentQuadLayout;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Runtime-only helper converting Sodium {@code TRANSLUCENT} quads into Layer 1c off-heap
 * 32-byte {@link TranslucentQuadLayout} records (Water SSR, OIT Translucent, Additive/Special).
 */
public final class TranslucentCaptureHelper {
    private TranslucentCaptureHelper() {
    }

    public static void captureTranslucent(
        MeshingCaptureContext ctx,
        ChunkVertexEncoder.Vertex[] vertices,
        BlockState state,
        int materialId,
        float nu0, float nv0,
        float nu1, float nv1,
        float nu2, float nv2,
        boolean emissive
    ) {
        boolean isWaterOrFluid = state != null && !state.getFluidState().isEmpty();
        boolean isAdditive = !isWaterOrFluid && emissive;
        int flags = 0;
        if (isWaterOrFluid) {
            flags |= TranslucentQuadLayout.FLAG_IS_FLUID | TranslucentQuadLayout.FLAG_IS_WATER;
        }
        if (emissive) {
            flags |= TranslucentQuadLayout.FLAG_EMISSIVE;
        }

        ChunkVertexEncoder.Vertex v0 = vertices[0];
        ChunkVertexEncoder.Vertex v1 = vertices[1];
        ChunkVertexEncoder.Vertex v2 = vertices[2];
        ChunkVertexEncoder.Vertex v3 = vertices[3];

        float e1x = v1.x - v0.x;
        float e1y = v1.y - v0.y;
        float e1z = v1.z - v0.z;
        float e2x = v3.x - v0.x;
        float e2y = v3.y - v0.y;
        float e2z = v3.z - v0.z;

        float h00 = clamp01(v0.y - (float) Math.floor(v0.y));
        float h10 = clamp01(v1.y - (float) Math.floor(v1.y));
        float h01 = clamp01(v3.y - (float) Math.floor(v3.y));
        float h11 = clamp01(v2.y - (float) Math.floor(v2.y));

        ctx.appendTranslucentQuad(
            isWaterOrFluid ? 0 : (isAdditive ? 2 : 1),
            v0.x, v0.y, v0.z,
            e1x, e1y, e1z,
            e2x, e2y, e2z,
            materialId,
            h00, h10, h01, h11,
            0.0f, 0.0f,
            nu0, nv0,
            nu1 - nu0, nv2 - nv0,
            flags
        );
    }

    private static float clamp01(float v) {
        return v <= 0.0f ? 0.0f : (v >= 1.0f ? 1.0f : v);
    }
}
