package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptSectionPayloadHolder;
import com.irisoptimize.bridge.meshing.SectionMeshPayload;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Attaches {@link SectionMeshPayload} to Sodium's {@link ChunkBuildOutput} and frees off-heap
 * memory deterministically in {@code ChunkBuildOutput.destroy()}.
 */
@Mixin(value = ChunkBuildOutput.class, remap = false)
public abstract class ChunkBuildOutputMixin implements IrisOptSectionPayloadHolder {
    @Unique
    private SectionMeshPayload irisOpt$payload;

    @Override
    public void irisOpt$setPayload(SectionMeshPayload payload) {
        if (this.irisOpt$payload != null && this.irisOpt$payload != payload) {
            this.irisOpt$payload.close();
        }
        this.irisOpt$payload = payload;
    }

    @Override
    public SectionMeshPayload irisOpt$getPayload() {
        return this.irisOpt$payload;
    }

    @Override
    public SectionMeshPayload irisOpt$takePayload() {
        SectionMeshPayload taken = this.irisOpt$payload;
        this.irisOpt$payload = null;
        return taken;
    }

    @Override
    public void irisOpt$clearAndClosePayload() {
        if (this.irisOpt$payload != null) {
            this.irisOpt$payload.close();
            this.irisOpt$payload = null;
        }
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void irisoptimize$destroyPayload(CallbackInfo ci) {
        irisOpt$clearAndClosePayload();
    }
}
