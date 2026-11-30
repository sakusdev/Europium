package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Synchronizes Sodium's {@link RenderSectionManager} section lifecycle and post-filter chunk
 * build uploads with {@link IrisOptimizeWorldRenderer}.
 */
@Mixin(value = RenderSectionManager.class, remap = false)
public abstract class RenderSectionManagerMixin {
    @Inject(method = "onSectionAdded(III)V", at = @At("RETURN"))
    private void irisoptimize$onSectionAdded(int x, int y, int z, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().onSectionAdded(x, y, z);
    }

    @WrapOperation(
        method = "processChunkBuildResults(Ljava/util/ArrayList;)Z",
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSectionManager;filterChunkBuildResults(Ljava/util/ArrayList;)Ljava/util/List;"
        )
    )
    private List<BuilderTaskOutput> irisoptimize$uploadFilteredSectionPayloads(
        ArrayList<BuilderTaskOutput> results,
        Operation<List<BuilderTaskOutput>> original
    ) {
        List<BuilderTaskOutput> filtered = original.call(results);
        if (RendererFallbackHooks.shouldInterceptMeshing()) {
            IrisOptimizeWorldRenderer.getInstance().uploadSectionPayloads(filtered);
            if (RendererFallbackHooks.shouldSuppressSodiumOpaqueUpload()) {
                IrisOptimizeWorldRenderer.suppressSodiumOpaqueAndCutoutMeshes(filtered);
            }
        }
        return filtered;
    }

    @Inject(method = "onSectionRemoved(III)V", at = @At("HEAD"))
    private void irisoptimize$onSectionRemoved(int x, int y, int z, CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().onSectionRemoved(x, y, z);
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void irisoptimize$onDestroy(CallbackInfo ci) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        IrisOptimizeWorldRenderer.getInstance().onSectionManagerDestroy();
    }
}
