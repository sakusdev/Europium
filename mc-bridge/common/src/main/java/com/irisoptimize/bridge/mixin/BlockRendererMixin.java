package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptCaptureTarget;
import com.irisoptimize.bridge.meshing.IrisOptShadeHolder;
import com.irisoptimize.bridge.meshing.MeshingCaptureContext;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.frapi.mesh.MutableQuadViewImpl;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures static {@code SOLID} and {@code CUTOUT} quads from Sodium's {@link BlockRenderer#bufferQuad}
 * after pass downgrade resolution, with zero GL calls on worker threads.
 */
@Mixin(BlockRenderer.class)
public abstract class BlockRendererMixin {
    @Shadow(remap = false)
    private ChunkBuildBuffers buffers;

    @Shadow(remap = false)
    private ChunkVertexEncoder.Vertex[] vertices;

    @Unique
    private TextureAtlasSprite irisOpt$capturedSprite;

    @Unique
    private TerrainRenderPass irisOpt$resolvedPass;

    @Inject(
        method = "bufferQuad(Lnet/caffeinemc/mods/sodium/client/render/frapi/mesh/MutableQuadViewImpl;[FLnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;)V",
        at = @At("HEAD"),
        remap = false
    )
    private void irisoptimize$resetQuadCaptureState(
        MutableQuadViewImpl quad,
        float[] brightness,
        Material material,
        CallbackInfo ci
    ) {
        this.irisOpt$capturedSprite = null;
        this.irisOpt$resolvedPass = null;
    }

    @WrapOperation(
        method = "bufferQuad(Lnet/caffeinemc/mods/sodium/client/render/frapi/mesh/MutableQuadViewImpl;[FLnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/pipeline/BlockRenderer;attemptPassDowngrade(Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;)Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;"
        )
    )
    private TerrainRenderPass irisoptimize$recordSprite(
        BlockRenderer instance,
        TextureAtlasSprite sprite,
        TerrainRenderPass pass,
        Operation<TerrainRenderPass> original
    ) {
        if (RendererFallbackHooks.shouldInterceptMeshing()) {
            this.irisOpt$capturedSprite = sprite;
        }
        return original.call(instance, sprite, pass);
    }

    @WrapOperation(
        method = "bufferQuad(Lnet/caffeinemc/mods/sodium/client/render/frapi/mesh/MutableQuadViewImpl;[FLnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildBuffers;get(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/buffers/ChunkModelBuilder;"
        ),
        remap = false
    )
    private ChunkModelBuilder irisoptimize$recordResolvedPass(
        ChunkBuildBuffers instance,
        TerrainRenderPass pass,
        Operation<ChunkModelBuilder> original
    ) {
        if (RendererFallbackHooks.shouldInterceptMeshing()) {
            this.irisOpt$resolvedPass = pass;
        }
        return original.call(instance, pass);
    }

    @Inject(
        method = "bufferQuad(Lnet/caffeinemc/mods/sodium/client/render/frapi/mesh/MutableQuadViewImpl;[FLnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;)V",
        at = @At("RETURN"),
        remap = false
    )
    private void irisoptimize$captureQuad(
        MutableQuadViewImpl quad,
        float[] brightness,
        Material material,
        CallbackInfo ci
    ) {
        TextureAtlasSprite sprite = this.irisOpt$capturedSprite;
        TerrainRenderPass pass = this.irisOpt$resolvedPass;
        this.irisOpt$capturedSprite = null;
        this.irisOpt$resolvedPass = null;
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        if (pass != DefaultTerrainRenderPasses.SOLID && pass != DefaultTerrainRenderPasses.CUTOUT) {
            return;
        }
        if (this.buffers == null) {
            return;
        }
        MeshingCaptureContext ctx = ((IrisOptCaptureTarget) (Object) this.buffers).irisOpt$getCaptureContext();
        if (ctx == null || !ctx.isActive()) {
            return;
        }
        BlockState state = ((AbstractBlockRenderContextAccessor) this).irisOpt$getBlockState();
        boolean noShade = ((IrisOptShadeHolder) this).irisOpt$consumeLastQuadNoShade();
        ctx.captureBlockRendererQuad(this.vertices, sprite, material, pass, state, noShade);
    }
}
