package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.meshing.EuropiumSectionPayloadHolder;
import org.sakus.europium.bridge.meshing.SectionMeshPayload;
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
public abstract class ChunkBuildOutputMixin implements EuropiumSectionPayloadHolder {
    @Unique
    private SectionMeshPayload europium$payload;

    @Override
    public void europium$setPayload(SectionMeshPayload payload) {
        if (this.europium$payload != null && this.europium$payload != payload) {
            this.europium$payload.close();
        }
        this.europium$payload = payload;
    }

    @Override
    public SectionMeshPayload europium$getPayload() {
        return this.europium$payload;
    }

    @Override
    public SectionMeshPayload europium$takePayload() {
        SectionMeshPayload taken = this.europium$payload;
        this.europium$payload = null;
        return taken;
    }

    @Override
    public void europium$clearAndClosePayload() {
        if (this.europium$payload != null) {
            this.europium$payload.close();
            this.europium$payload = null;
        }
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void europium$destroyPayload(CallbackInfo ci) {
        europium$clearAndClosePayload();
    }
}
