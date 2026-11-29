package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptBuildContextHolder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Releases native scratch buffers on Sodium's main-thread {@code localContext} when {@link ChunkBuilder#shutdown()}
 * completes without leaking off-heap memory.
 */
@Mixin(value = ChunkBuilder.class, remap = false)
public abstract class ChunkBuilderMixin {
    @Shadow
    @Final
    private ChunkBuildContext localContext;

    @Inject(method = "shutdown()V", at = @At("RETURN"))
    private void irisoptimize$releaseLocalCaptureContext(CallbackInfo ci) {
        if (this.localContext != null) {
            ((IrisOptBuildContextHolder) (Object) this.localContext).irisOpt$getCaptureContext().releaseNativeBuffers();
        }
    }
}
