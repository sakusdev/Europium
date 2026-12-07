package org.sakus.europium.bridge.mixin;

import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.material.Material;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import org.sakus.europium.bridge.meshing.EuropiumCaptureTarget;
import org.sakus.europium.bridge.meshing.EuropiumMeshBufferTarget;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Unified quad capture hook at {@link ChunkMeshBufferBuilder#push}, capturing vanilla/Embeddium
 * {@code BlockRenderer}, FRAPI/Indigo ({@code BetterGrassify}), {@code SinkingVertexBuilder}
 * ({@code Copycats} / CCL / custom {@code BlockRendererRegistry}), {@code FluidRenderer}, and
 * {@code MeshAppender} quads on worker threads without allocations.
 */
@Mixin(value = ChunkMeshBufferBuilder.class, remap = false)
public abstract class ChunkMeshBufferBuilderMixin implements EuropiumMeshBufferTarget {
    @Unique
    private EuropiumCaptureTarget europium$ownerBuffers;

    @Unique
    private TerrainRenderPass europium$ownerPass;

    @Override
    public void europium$bindOwner(EuropiumCaptureTarget ownerBuffers, TerrainRenderPass ownerPass) {
        this.europium$ownerBuffers = ownerBuffers;
        this.europium$ownerPass = ownerPass;
    }

    @Inject(
        method = "push([Lme/jellysquid/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;Lme/jellysquid/mods/sodium/client/render/chunk/terrain/material/Material;)V",
        at = @At("HEAD")
    )
    private void europium$capturePushedQuad(
        ChunkVertexEncoder.Vertex[] vertices,
        Material material,
        CallbackInfo ci
    ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing() || this.europium$ownerBuffers == null) {
            return;
        }
        MeshingCaptureContext ctx = this.europium$ownerBuffers.europium$getCaptureContext();
        if (ctx == null || !ctx.isActive()) {
            return;
        }
        TerrainRenderPass pass = (material != null && material.pass != null) ? material.pass : this.europium$ownerPass;
        ctx.captureBlockRendererQuad(
            vertices,
            ctx.getPendingSpriteHint(),
            material,
            pass,
            ctx.getCurrentBlockState(),
            ctx.isPendingNoShade()
        );
    }
}
