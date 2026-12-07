package org.sakus.europium.bridge.mixin;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import me.jellysquid.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import me.jellysquid.mods.sodium.client.render.chunk.compile.buffers.BakedChunkModelBuilder;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import org.sakus.europium.bridge.meshing.EuropiumCaptureTarget;
import org.sakus.europium.bridge.meshing.EuropiumMeshBufferTarget;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Links Sodium/Embeddium's per-worker {@link ChunkBuildBuffers} and all of its backing
 * {@link ChunkMeshBufferBuilder} instances to the active {@link MeshingCaptureContext}.
 */
@Mixin(value = ChunkBuildBuffers.class, remap = false)
public abstract class ChunkBuildBuffersMixin implements EuropiumCaptureTarget {
    @Shadow
    @Final
    private Reference2ReferenceOpenHashMap<TerrainRenderPass, BakedChunkModelBuilder> builders;

    @Unique
    private MeshingCaptureContext europium$captureContext;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void europium$bindMeshBufferOwners(CallbackInfo ci) {
        if (this.builders == null) {
            return;
        }
        for (Map.Entry<TerrainRenderPass, BakedChunkModelBuilder> entry : this.builders.entrySet()) {
            TerrainRenderPass pass = entry.getKey();
            BakedChunkModelBuilder builder = entry.getValue();
            if (builder == null) {
                continue;
            }
            for (ModelQuadFacing facing : ModelQuadFacing.VALUES) {
                ChunkMeshBufferBuilder meshBuf = builder.getVertexBuffer(facing);
                if (meshBuf != null) {
                    ((EuropiumMeshBufferTarget) (Object) meshBuf).europium$bindOwner(this, pass);
                }
            }
        }
    }

    @Override
    public void europium$setCaptureContext(MeshingCaptureContext context) {
        this.europium$captureContext = context;
    }

    @Override
    public MeshingCaptureContext europium$getCaptureContext() {
        return this.europium$captureContext;
    }
}
