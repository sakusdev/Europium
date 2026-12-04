package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.bridge.render.RendererFallbackHooks;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Suppresses vanilla blocky clouds in the Overworld when IrisOptimize custom sky / volumetric
 * clouds are active, leaving {@code FALLBACK_SODIUM} and default mode completely untouched.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(
        method = "renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void irisoptimize$suppressVanillaCloudsWhenCustomSkyActive(
        PoseStack poseStack,
        Matrix4f frustumMatrix,
        Matrix4f projectionMatrix,
        float partialTick,
        double camX,
        double camY,
        double camZ,
        CallbackInfo ci
    ) {
        if (RendererFallbackHooks.shouldExecuteMvpRender()
            && IrisOptimizeWorldRenderer.getInstance().shouldSuppressVanillaClouds()) {
            ci.cancel();
        }
    }
}
