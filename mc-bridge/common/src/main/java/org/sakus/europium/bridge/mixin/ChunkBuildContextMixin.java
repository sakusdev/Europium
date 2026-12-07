package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.meshing.EuropiumBuildContextHolder;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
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
public abstract class ChunkBuildContextMixin implements EuropiumBuildContextHolder {
    @Unique
    private final MeshingCaptureContext europium$captureContext =
        new MeshingCaptureContext(EuropiumWorldRenderer.getInstance().materialMapper());

    @Override
    public MeshingCaptureContext europium$getCaptureContext() {
        return this.europium$captureContext;
    }

    @Inject(method = "cleanup()V", at = @At("HEAD"))
    private void europium$cleanupCaptureContext(CallbackInfo ci) {
        this.europium$captureContext.abortAndReset();
    }
}
