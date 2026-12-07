package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.meshing.EuropiumBuildContextHolder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Releases native scratch buffers on each worker thread's {@link ChunkBuildContext} when
 * {@code ChunkBuilder$WorkerRunnable.run()} exits.
 */
@Mixin(
    targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder$WorkerRunnable",
    remap = false
)
public abstract class ChunkBuilderWorkerMixin {
    @Shadow
    @Final
    private ChunkBuildContext context;

    @Inject(method = "run()V", at = @At("RETURN"))
    private void europium$releaseWorkerCaptureContext(CallbackInfo ci) {
        if (this.context != null) {
            ((EuropiumBuildContextHolder) (Object) this.context).europium$getCaptureContext().releaseNativeBuffers();
        }
    }
}
