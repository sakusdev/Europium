package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptCaptureTarget;
import com.irisoptimize.bridge.meshing.MeshingCaptureContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Links Sodium's per-worker {@link ChunkBuildBuffers} to the active {@link MeshingCaptureContext}.
 */
@Mixin(value = ChunkBuildBuffers.class, remap = false)
public abstract class ChunkBuildBuffersMixin implements IrisOptCaptureTarget {
    @Unique
    private MeshingCaptureContext irisOpt$captureContext;

    @Override
    public void irisOpt$setCaptureContext(MeshingCaptureContext context) {
        this.irisOpt$captureContext = context;
    }

    @Override
    public MeshingCaptureContext irisOpt$getCaptureContext() {
        return this.irisOpt$captureContext;
    }
}
