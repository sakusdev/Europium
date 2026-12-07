package org.sakus.europium.bridge.mixin;

import me.jellysquid.mods.sodium.client.model.light.data.QuadLightData;
import me.jellysquid.mods.sodium.client.model.quad.BakedQuadView;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import me.jellysquid.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderContext;
import me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.material.Material;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.world.phys.Vec3;
import org.sakus.europium.bridge.meshing.EuropiumCaptureTarget;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures static {@code SOLID} and {@code CUTOUT} quads from Embeddium's {@link BlockRenderer#writeGeometry}
 * with zero GL calls on worker threads.
 */
@Mixin(value = BlockRenderer.class, remap = false)
public abstract class BlockRendererMixin {
    @Shadow
    @Final
    private ChunkVertexEncoder.Vertex[] vertices;

    @Unique
    private ChunkBuildBuffers europium$activeBuffers;

    @Inject(
        method = "renderModel(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V",
        at = @At("HEAD")
    )
    private void europium$beginRenderModel(
        BlockRenderContext ctx,
        ChunkBuildBuffers buffers,
        CallbackInfo ci
    ) {
        this.europium$activeBuffers = buffers;
    }

    @Inject(
        method = "renderModel(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V",
        at = @At("RETURN")
    )
    private void europium$endRenderModel(
        BlockRenderContext ctx,
        ChunkBuildBuffers buffers,
        CallbackInfo ci
    ) {
        this.europium$activeBuffers = null;
    }

    @Inject(
        method = "writeGeometry(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;Lnet/minecraft/world/phys/Vec3;Lme/jellysquid/mods/sodium/client/render/chunk/terrain/material/Material;Lme/jellysquid/mods/sodium/client/model/quad/BakedQuadView;[ILme/jellysquid/mods/sodium/client/model/light/data/QuadLightData;)V",
        at = @At("RETURN")
    )
    private void europium$captureQuad(
        BlockRenderContext blockCtx,
        ChunkModelBuilder builder,
        Vec3 offset,
        Material material,
        BakedQuadView quad,
        int[] colors,
        QuadLightData lightData,
        CallbackInfo ci
    ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing() || this.europium$activeBuffers == null || material == null) {
            return;
        }
        TerrainRenderPass pass = material.pass;
        if (pass != DefaultTerrainRenderPasses.SOLID && pass != DefaultTerrainRenderPasses.CUTOUT) {
            return;
        }
        MeshingCaptureContext ctx = ((EuropiumCaptureTarget) (Object) this.europium$activeBuffers).europium$getCaptureContext();
        if (ctx == null || !ctx.isActive()) {
            return;
        }
        ctx.captureBlockRendererQuad(this.vertices, quad.getSprite(), material, pass, blockCtx.state(), !quad.hasShade());
    }
}
