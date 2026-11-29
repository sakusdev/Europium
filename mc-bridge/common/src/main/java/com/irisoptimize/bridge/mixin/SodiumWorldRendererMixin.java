package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks {@link SodiumWorldRenderer#setupTerrain}, {@link SodiumWorldRenderer#drawChunkLayer}, and level lifecycle
 * methods to execute the Phase 1 MVP V-Buffer pipeline once per frame when {@code ACTIVE_GL46} is active.
 */
@Mixin(SodiumWorldRenderer.class)
public abstract class SodiumWorldRendererMixin {
    @Shadow(remap = false)
    private RenderSectionManager renderSectionManager;

    @Inject(
        method = "setupTerrain(Lnet/minecraft/client/Camera;Lnet/caffeinemc/mods/sodium/client/render/viewport/Viewport;ZZ)V",
        at = @At("HEAD")
    )
    private void irisoptimize$beginTerrainFrame(
        Camera camera,
        Viewport viewport,
        boolean hasForcedFrustum,
        boolean spectator,
        CallbackInfo ci
    ) {
        if (RendererFallbackHooks.shouldExecuteMvpRender()) {
            IrisOptimizeWorldRenderer.getInstance().beginTerrainFrame();
        }
    }

    @Inject(
        method = "drawChunkLayer(Lnet/minecraft/client/renderer/RenderType;Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;DDD)V",
        at = @At("HEAD")
    )
    private void irisoptimize$renderMvpTerrainLayer(
        RenderType renderLayer,
        ChunkRenderMatrices matrices,
        double x,
        double y,
        double z,
        CallbackInfo ci
    ) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        if (renderLayer == RenderType.solid()) {
            IrisOptimizeWorldRenderer.getInstance().renderTerrainFrameFromSodium(
                this.renderSectionManager,
                matrices,
                x,
                y,
                z
            );
        }
    }

    @Inject(method = "loadLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("RETURN"))
    private void irisoptimize$onLoadLevel(ClientLevel level, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().onLevelLoad();
    }

    @Inject(method = "unloadLevel()V", at = @At("HEAD"), remap = false)
    private void irisoptimize$onUnloadLevel(CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().onLevelUnload();
    }

    @Inject(method = "reload()V", at = @At("HEAD"), remap = false)
    private void irisoptimize$onReload(CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().onRendererReload();
    }
}
