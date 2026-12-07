package org.sakus.europium.bridge.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.bridge.glfw.GlfwContextNegotiator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * M4 2-stage OpenGL 4.6 Core negotiation & post-capability verification on Minecraft's {@link Window}.
 * Uses MixinExtras {@link WrapOperation} and {@code @At("TAIL")} constructor injection for SpongePowered Mixin 0.8.5.
 */
@Mixin(Window.class)
public abstract class WindowMixin {
    @WrapOperation(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraftforge/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J",
            remap = false
        ),
        require = 0
    )
    private long europium$negotiateGl46Context(
        IntSupplier widthSupplier,
        IntSupplier heightSupplier,
        Supplier<String> titleSupplier,
        LongSupplier monitorSupplier,
        Operation<Long> original
    ) {
        return GlfwContextNegotiator.negotiateCreateWindow(
            EuropiumBootstrap.isForcedFallbackConfigured(),
            EuropiumBootstrap.isGlDebugEnabled(),
            GLFW::glfwWindowHint,
            () -> original.call(widthSupplier, heightSupplier, titleSupplier, monitorSupplier),
            () -> GLFW.glfwGetError(null),
            EuropiumBootstrap::forceFallbackSodium
        );
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void europium$evaluateCurrentGlContext(CallbackInfo ci) {
        EuropiumBootstrap.evaluateCurrentGlContext();
        EuropiumBootstrap.configureGlDebugOutput();
    }
}
