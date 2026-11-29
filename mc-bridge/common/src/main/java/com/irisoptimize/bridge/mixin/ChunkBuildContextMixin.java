package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptBuildContextHolder;
import com.irisoptimize.bridge.meshing.MeshingCaptureContext;
import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Attaches an isolated {@link MeshingCaptureContext} to each {@link ChunkBuildContext} (worker
 * threads and main-thread {@code tryStealTask} local context) and frees its scratch buffers on
 * {@code cleanup()}.
 */
@Mixin(value = ChunkBuildContext.class, remap = false)
public abstract class ChunkBuildContextMixin implements IrisOptBuildContextHolder {
    @Unique
    private final MeshingCaptureContext irisOpt$captureContext =
        new MeshingCaptureContext(IrisOptimizeWorldRenderer.getInstance().materialMapper());

    @Override
    public MeshingCaptureContext irisOpt$getCaptureContext() {
        return this.irisOpt$captureContext;
    }

    @Inject(method = "cleanup()V", at = @At("HEAD"))
    private void irisoptimize$cleanupCaptureContext(CallbackInfo ci) {
        this.irisOpt$captureContext.abortAndReset();
    }
}
