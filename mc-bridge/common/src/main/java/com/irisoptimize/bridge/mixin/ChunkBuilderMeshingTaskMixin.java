package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptBuildContextHolder;
import com.irisoptimize.bridge.meshing.IrisOptCaptureTarget;
import com.irisoptimize.bridge.meshing.IrisOptSectionPayloadHolder;
import com.irisoptimize.bridge.meshing.MeshingCaptureContext;
import com.irisoptimize.bridge.meshing.SectionMeshPayload;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.util.task.CancellationToken;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hooks Sodium's {@link ChunkBuilderMeshingTask#execute} to initialize and finalize CPU-only
 * off-heap {@link SectionMeshPayload} extraction (safe under {@code ChunkBuilder.tryStealTask}).
 */
@Mixin(value = ChunkBuilderMeshingTask.class, remap = false)
public abstract class ChunkBuilderMeshingTaskMixin {
    @Inject(
        method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
        at = @At("HEAD")
    )
    private void irisoptimize$beginCapture(
        ChunkBuildContext buildContext,
        CancellationToken cancellationToken,
        CallbackInfoReturnable<ChunkBuildOutput> cir
    ) {
        if (!RendererFallbackHooks.shouldInterceptMeshing()) {
            return;
        }
        RenderSection section = ((ChunkBuilderTaskAccessor) this).irisOpt$getRenderSection();
        MeshingCaptureContext ctx = ((IrisOptBuildContextHolder) (Object) buildContext).irisOpt$getCaptureContext();
        ctx.beginSection(section.getChunkX(), section.getChunkY(), section.getChunkZ());
        ((IrisOptCaptureTarget) (Object) buildContext.buffers).irisOpt$setCaptureContext(ctx);
    }

    @Inject(
        method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;",
        at = @At("RETURN")
    )
    private void irisoptimize$endCapture(
        ChunkBuildContext buildContext,
        CancellationToken cancellationToken,
        CallbackInfoReturnable<ChunkBuildOutput> cir
    ) {
        ((IrisOptCaptureTarget) (Object) buildContext.buffers).irisOpt$setCaptureContext(null);
        MeshingCaptureContext ctx = ((IrisOptBuildContextHolder) (Object) buildContext).irisOpt$getCaptureContext();
        ChunkBuildOutput output = cir.getReturnValue();
        if (output == null || !RendererFallbackHooks.shouldInterceptMeshing()) {
            ctx.abortAndReset();
            return;
        }
        SectionMeshPayload payload = ctx.buildPayloadAndReset();
        if (payload != null) {
            ((IrisOptSectionPayloadHolder) (Object) output).irisOpt$setPayload(payload);
        }
    }
}
