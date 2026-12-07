package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.jellysquid.mods.sodium.client.render.chunk.RenderSectionManager;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Synchronizes Sodium's {@link RenderSectionManager} section lifecycle and post-filter chunk
 * build uploads with {@link EuropiumWorldRenderer}.
 */
@Mixin(value = RenderSectionManager.class, remap = false)
public abstract class RenderSectionManagerMixin {
    @Inject(method = "onSectionAdded(III)V", at = @At("RETURN"))
    private void europium$onSectionAdded(int x, int y, int z, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onSectionAdded(x, y, z);
    }

    @WrapOperation(
        method = "processChunkBuildResults(Ljava/util/ArrayList;)V",
        at = @At(
            value = "INVOKE",
            target = "Lme/jellysquid/mods/sodium/client/render/chunk/RenderSectionManager;filterChunkBuildResults(Ljava/util/ArrayList;)Ljava/util/List;"
        )
    )
    private List<ChunkBuildOutput> europium$uploadFilteredSectionPayloads(
        ArrayList<ChunkBuildOutput> results,
        Operation<List<ChunkBuildOutput>> original
    ) {
        List<ChunkBuildOutput> filtered = original.call(results);
        if (RendererFallbackHooks.shouldInterceptMeshing()) {
            EuropiumWorldRenderer.getInstance().uploadSectionPayloads(filtered);
            if (RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload()) {
                EuropiumWorldRenderer.suppressSodiumOpaqueAndCutoutMeshes(filtered);
            }
        }
        return filtered;
    }

    @Inject(method = "onSectionRemoved(III)V", at = @At("HEAD"))
    private void europium$onSectionRemoved(int x, int y, int z, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onSectionRemoved(x, y, z);
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void europium$onDestroy(CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        EuropiumWorldRenderer.getInstance().onSectionManagerDestroy();
    }
}
