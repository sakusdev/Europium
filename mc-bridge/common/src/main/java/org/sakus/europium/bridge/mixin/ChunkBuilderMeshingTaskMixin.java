package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.meshing.EuropiumBuildContextHolder;
import org.sakus.europium.bridge.meshing.EuropiumCaptureTarget;
import org.sakus.europium.bridge.meshing.EuropiumSectionPayloadHolder;
import org.sakus.europium.bridge.meshing.MeshingCaptureContext;
import org.sakus.europium.bridge.meshing.SectionMeshPayload;
import org.sakus.europium.bridge.meshing.VoxelMaskCaptureHelper;
import org.sakus.europium.bridge.render.RendererFallbackHooks;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.util.task.CancellationToken;
import net.caffeinemc.mods.sodium.client.world.cloned.ChunkRenderContext;
import net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSection;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hooks Sodium's {@link ChunkBuilderMeshingTask#execute} to initialize and finalize CPU-only
 * off-heap {@link SectionMeshPayload} extraction (safe under {@code ChunkBuilder.tryStealTask}).
 */
@Mixin(value = ChunkBuilderMeshingTask.class, remap = false)
public abstract class ChunkBuilderMeshingTaskMixin {
    @Shadow
    @Final
    private ChunkRenderContext renderContext;

    @Inject(
        method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
        at = @At("HEAD")
    )
    private void europium$beginCapture(
        ChunkBuildContext buildContext,
        CancellationToken cancellationToken,
        CallbackInfoReturnable<ChunkBuildOutput> cir
    ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        RenderSection section = ((ChunkBuilderTaskAccessor) this).europium$getRenderSection();
        int secX = section.getChunkX();
        int secY = section.getChunkY();
        int secZ = section.getChunkZ();
        MeshingCaptureContext ctx = ((EuropiumBuildContextHolder) (Object) buildContext).europium$getCaptureContext();
        ctx.beginSection(secX, secY, secZ);
        if (this.renderContext != null && this.renderContext.getSections() != null) {
            for (ClonedChunkSection cloned : this.renderContext.getSections()) {
                if (cloned != null) {
                    SectionPos pos = cloned.getPosition();
                    if (pos != null && pos.x() == secX && pos.y() == secY && pos.z() == secZ) {
                        ctx.captureSectionLight(
                            cloned.getLightArray(LightLayer.SKY),
                            cloned.getLightArray(LightLayer.BLOCK)
                        );
                        VoxelMaskCaptureHelper.captureSectionVoxelMasks(ctx, cloned.getBlockData());
                        break;
                    }
                }
            }
        }
        ((EuropiumCaptureTarget) (Object) buildContext.buffers).europium$setCaptureContext(ctx);
    }

    @Inject(
        method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
        at = @At("RETURN")
    )
    private void europium$endCapture(
        ChunkBuildContext buildContext,
        CancellationToken cancellationToken,
        CallbackInfoReturnable<ChunkBuildOutput> cir
    ) {
        ((EuropiumCaptureTarget) (Object) buildContext.buffers).europium$setCaptureContext(null);
        MeshingCaptureContext ctx = ((EuropiumBuildContextHolder) (Object) buildContext).europium$getCaptureContext();
        ChunkBuildOutput output = cir.getReturnValue();
        if (output == null || !RendererFallbackHooks.shouldInterceptMeshing()) {
            ctx.abortAndReset();
            return;
        }
        SectionMeshPayload payload = ctx.buildPayloadAndReset();
        if (payload != null) {
            ((EuropiumSectionPayloadHolder) (Object) output).europium$setPayload(payload);
        }
    }
}
