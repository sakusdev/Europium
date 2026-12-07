package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import com.mojang.blaze3d.vertex.PoseStack;
import me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer;
import me.jellysquid.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import me.jellysquid.mods.sodium.client.render.chunk.RenderSectionManager;
import me.jellysquid.mods.sodium.client.render.viewport.Viewport;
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
        method = "setupTerrain(Lnet/minecraft/client/Camera;Lme/jellysquid/mods/sodium/client/render/viewport/Viewport;IZZ)V",
        at = @At("HEAD"),
        remap = false
    )
    private void europium$beginTerrainFrame(
        Camera camera,
        Viewport viewport,
        int frame,
        boolean spectator,
        boolean updateChunksImmediately,
        CallbackInfo ci
    ) {
        if (RendererFallbackHooks.shouldExecuteMvpRender()) {
            EuropiumWorldRenderer.getInstance().beginTerrainFrame();
        }
    }

    @Inject(
        method = "drawChunkLayer(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/PoseStack;DDD)V",
        at = @At("HEAD"),
        remap = false
    )
    private void europium$renderMvpTerrainLayer(
        RenderType renderLayer,
        PoseStack poseStack,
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
                ChunkRenderMatrices.from(poseStack),
                x,
                y,
                z
            );
        }
    }

    @Inject(method = "loadWorld(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("RETURN"), remap = false)
    private void europium$onLoadLevel(ClientLevel level, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldExecuteMvpRender()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onLevelLoad();
    }

    @Inject(method = "unloadWorld()V", at = @At("HEAD"), remap = false)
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
