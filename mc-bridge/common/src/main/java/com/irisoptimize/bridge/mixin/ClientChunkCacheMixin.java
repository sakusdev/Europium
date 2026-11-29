package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks Minecraft's {@link ClientChunkCache#onLightUpdate} to push light-dirty section coordinates
 * into {@link IrisOptimizeWorldRenderer} for zero-rebuild Sparse Light Pool DMA updates.
 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin {
    @Inject(method = "onLightUpdate", at = @At("TAIL"))
    private void irisoptimize$onLightUpdate(LightLayer layer, SectionPos pos, CallbackInfo ci) {
        if (pos == null || !RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().queueLightDirtySection(pos.x(), pos.y(), pos.z());
    }
}
