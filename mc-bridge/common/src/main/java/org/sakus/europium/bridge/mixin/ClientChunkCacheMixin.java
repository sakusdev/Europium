package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks Minecraft's {@link ClientChunkCache#onLightUpdate} to push light-dirty section coordinates
 * into {@link EuropiumWorldRenderer} for zero-rebuild Sparse Light Pool DMA updates.
 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin {
    @Inject(method = "onLightUpdate", at = @At("TAIL"))
    private void europium$onLightUpdate(LightLayer layer, SectionPos pos, CallbackInfo ci) {
        if (pos == null || !RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().queueLightDirtySection(pos.x(), pos.y(), pos.z());
    }
}
