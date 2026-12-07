package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.render.RendererFallbackHooks;
import me.jellysquid.mods.sodium.client.gl.device.CommandList;
import me.jellysquid.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import me.jellysquid.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.viewport.CameraTransform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Cancels Sodium's {@code SOLID} and {@code CUTOUT} terrain draws when {@code ACTIVE_GL46} is
 * active, while leaving {@code TRANSLUCENT} (Phase 4) and {@code FALLBACK_SODIUM} untouched.
 */
@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class DefaultChunkRendererMixin {
    @Inject(
        method = "render(Lme/jellysquid/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lme/jellysquid/mods/sodium/client/gl/device/CommandList;Lme/jellysquid/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lme/jellysquid/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lme/jellysquid/mods/sodium/client/render/viewport/CameraTransform;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void europium$cancelSolidAndCutoutDraws(
        ChunkRenderMatrices matrices,
        CommandList commandList,
        ChunkRenderListIterable renderLists,
        TerrainRenderPass pass,
        CameraTransform camera,
        CallbackInfo ci
    ) {
        if (!RendererFallbackHooks.shouldCancelSodiumDraw()) {
            return;
        }
        if (pass == DefaultTerrainRenderPasses.SOLID || pass == DefaultTerrainRenderPasses.CUTOUT) {
            ci.cancel();
        } else if (pass == DefaultTerrainRenderPasses.TRANSLUCENT && RendererFallbackHooks.shouldCancelSodiumTranslucent()) {
            ci.cancel();
        }
    }
}
