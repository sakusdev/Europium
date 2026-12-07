package org.sakus.europium.bridge.mixin;

import me.jellysquid.mods.sodium.client.model.light.data.QuadLightData;
import me.jellysquid.mods.sodium.client.model.quad.BakedQuadView;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import me.jellysquid.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderContext;
import me.jellysquid.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.material.Material;
import net.minecraft.world.phys.Vec3;
import org.sakus.europium.bridge.meshing.EuropiumCaptureTarget;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Provides active {@link net.minecraft.world.level.block.state.BlockState} and per-quad
 * sprite/shade hints to {@link MeshingCaptureContext} during {@link BlockRenderer} execution,
 * while {@link ChunkMeshBufferBuilderMixin#europium$capturePushedQuad} captures all quad paths uniformly.
 */
@Mixin(value = BlockRenderer.class, remap = false)
public abstract class BlockRendererMixin {
    @Unique
    private ChunkBuildBuffers europium$activeBuffers;

    @Inject(
        method = "renderModel(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V",
        at = @At("HEAD")
    )
    private void europium$beginRenderModel(
        BlockRenderContext blockCtx,
        ChunkBuildBuffers buffers,
        CallbackInfo ci
    ) {
        this.europium$activeBuffers = buffers;
        if (!RendererFallbackHooks.shouldInterceptMeshing() || buffers == null) {
            return;
        }
        MeshingCaptureContext ctx = ((EuropiumCaptureTarget) (Object) buffers).europium$getCaptureContext();
        if (ctx != null && ctx.isActive()) {
            ctx.setCurrentBlockState(blockCtx != null ? blockCtx.state() : null);
        }
    }

    @Inject(
        method = "renderModel(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;)V",
        at = @At("RETURN")
    )
    private void europium$endRenderModel(
        BlockRenderContext blockCtx,
        ChunkBuildBuffers buffers,
        CallbackInfo ci
    ) {
        if (buffers != null) {
            MeshingCaptureContext ctx = ((EuropiumCaptureTarget) (Object) buffers).europium$getCaptureContext();
            if (ctx != null) {
                ctx.setCurrentBlockState(null);
                ctx.clearPendingQuadHint();
            }
        }
        this.europium$activeBuffers = null;
    }

    @Inject(
        method = "writeGeometry(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;Lnet/minecraft/world/phys/Vec3;Lme/jellysquid/mods/sodium/client/render/chunk/terrain/material/Material;Lme/jellysquid/mods/sodium/client/model/quad/BakedQuadView;[ILme/jellysquid/mods/sodium/client/model/light/data/QuadLightData;)V",
        at = @At("HEAD")
    )
    private void europium$setQuadHint(
        BlockRenderContext blockCtx,
        ChunkModelBuilder builder,
        Vec3 offset,
        Material material,
        BakedQuadView quad,
        int[] colors,
        QuadLightData lightData,
        CallbackInfo ci
    ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing() || this.europium$activeBuffers == null) {
            return;
        }
        MeshingCaptureContext ctx = ((EuropiumCaptureTarget) (Object) this.europium$activeBuffers).europium$getCaptureContext();
        if (ctx != null && ctx.isActive()) {
            ctx.setPendingQuadHint(quad != null ? quad.getSprite() : null, quad != null && !quad.hasShade());
        }
    }

    @Inject(
        method = "writeGeometry(Lme/jellysquid/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderContext;Lme/jellysquid/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;Lnet/minecraft/world/phys/Vec3;Lme/jellysquid/mods/sodium/client/render/chunk/terrain/material/Material;Lme/jellysquid/mods/sodium/client/model/quad/BakedQuadView;[ILme/jellysquid/mods/sodium/client/model/light/data/QuadLightData;)V",
        at = @At("RETURN")
    )
    private void europium$clearQuadHint(
        BlockRenderContext blockCtx,
        ChunkModelBuilder builder,
        Vec3 offset,
        Material material,
        BakedQuadView quad,
        int[] colors,
        QuadLightData lightData,
        CallbackInfo ci
    ) {
        if (this.europium$activeBuffers == null) {
            return;
        }
        MeshingCaptureContext ctx = ((EuropiumCaptureTarget) (Object) this.europium$activeBuffers).europium$getCaptureContext();
        if (ctx != null) {
            ctx.clearPendingQuadHint();
        }
    }
}
