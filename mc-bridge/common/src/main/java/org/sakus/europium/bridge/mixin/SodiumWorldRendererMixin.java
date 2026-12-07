package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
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
    private void europium$beginTerrainFrame(
        Camera camera,
        Viewport viewport,
        boolean hasForcedFrustum,
        boolean spectator,
        CallbackInfo ci
    ) {
        if (RendererFallbackHooks.shouldExecuteMvpRender()) {
            EuropiumWorldRenderer.getInstance().beginTerrainFrame();
        }
    }

    @Inject(
        method = "drawChunkLayer(Lnet/minecraft/client/renderer/RenderType;Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;DDD)V",
        at = @At("HEAD")
    )
    private void europium$renderMvpTerrainLayer(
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
            EuropiumWorldRenderer.getInstance().renderTerrainFrameFromSodium(
                this.renderSectionManager,
                matrices,
                x,
                y,
                z
            );
        }
    }

    @Inject(method = "loadLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("RETURN"))
    private void europium$onLoadLevel(ClientLevel level, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onLevelLoad();
    }

    @Inject(method = "unloadLevel()V", at = @At("HEAD"), remap = false)
    private void europium$onUnloadLevel(CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onLevelUnload();
    }

    @Inject(method = "reload()V", at = @At("HEAD"), remap = false)
    private void europium$onReload(CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onRendererReload();
    }
}
