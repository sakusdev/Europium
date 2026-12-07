package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.meshing.EuropiumCaptureTarget;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Links Sodium's per-worker {@link ChunkBuildBuffers} to the active {@link MeshingCaptureContext}.
 */
@Mixin(value = ChunkBuildBuffers.class, remap = false)
public abstract class ChunkBuildBuffersMixin implements EuropiumCaptureTarget {
    @Unique
    private MeshingCaptureContext europium$captureContext;

    @Override
    public void europium$setCaptureContext(MeshingCaptureContext context) {
        this.europium$captureContext = context;
    }

    @Override
    public MeshingCaptureContext europium$getCaptureContext() {
        return this.europium$captureContext;
    }
}
