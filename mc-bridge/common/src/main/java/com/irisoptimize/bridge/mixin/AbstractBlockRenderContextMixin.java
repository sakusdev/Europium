package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.meshing.IrisOptShadeHolder;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.caffeinemc.mods.sodium.client.model.light.LightPipeline;
import net.caffeinemc.mods.sodium.client.model.light.data.QuadLightData;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.caffeinemc.mods.sodium.client.render.frapi.render.AbstractBlockRenderContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Captures Sodium's {@code quad.hasShade()} flag directly from {@link LightPipeline#calculate}
 * without referencing Fabric API {@code QuadEmitter}/{@code ShadeMode} types in {@code common}.
 */
@Mixin(AbstractBlockRenderContext.class)
public abstract class AbstractBlockRenderContextMixin implements IrisOptShadeHolder {
    @Unique
    private boolean irisOpt$lastQuadHasShade = true;

    @WrapOperation(
        method = "shadeQuad(Lnet/caffeinemc/mods/sodium/client/render/frapi/mesh/MutableQuadViewImpl;Lnet/caffeinemc/mods/sodium/client/model/light/LightMode;ZLnet/fabricmc/fabric/api/renderer/v1/material/ShadeMode;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/model/light/LightPipeline;calculate(Lnet/caffeinemc/mods/sodium/client/model/quad/ModelQuadView;Lnet/minecraft/core/BlockPos;Lnet/caffeinemc/mods/sodium/client/model/light/data/QuadLightData;Lnet/minecraft/core/Direction;Lnet/minecraft/core/Direction;ZZ)V"
        )
    )
    private void irisoptimize$captureQuadShadeFlag(
        LightPipeline instance,
        ModelQuadView quad,
        BlockPos pos,
        QuadLightData out,
        Direction cullFace,
        Direction lightFace,
        boolean shade,
        boolean enhanced,
        Operation<Void> original
    ) {
        if (RendererFallbackHooks.shouldInterceptMeshing()) {
            this.irisOpt$lastQuadHasShade = shade;
        }
        original.call(instance, quad, pos, out, cullFace, lightFace, shade, enhanced);
    }

    @Override
    public boolean irisOpt$consumeLastQuadNoShade() {
        boolean noShade = !this.irisOpt$lastQuadHasShade;
        this.irisOpt$lastQuadHasShade = true;
        return noShade;
    }
}
