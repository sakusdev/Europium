package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.bridge.glfw.GlfwContextNegotiator;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M4 2-stage OpenGL 4.6 Core negotiation & post-capability verification on Minecraft's {@link Window}.
 * Uses MixinExtras {@link WrapOperation} (never {@code @Redirect}) to coexist with Sodium 0.6.13.
 */
@Mixin(Window.class)
public abstract class WindowMixin {
    @WrapOperation(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J",
            remap = false
        ),
        require = 0
    )
    private long europium$negotiateGl46Context(
        int width,
        int height,
        CharSequence title,
        long monitor,
        long share,
        Operation<Long> original
    ) {
        return GlfwContextNegotiator.negotiateCreateWindow(
            EuropiumBootstrap.isForcedFallbackConfigured(),
            EuropiumBootstrap.isGlDebugEnabled(),
            GLFW::glfwWindowHint,
            () -> original.call(width, height, title, monitor, share),
            () -> GLFW.glfwGetError(null),
            EuropiumBootstrap::forceFallbackSodium
        );
    }

    @Inject(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL;createCapabilities()Lorg/lwjgl/opengl/GLCapabilities;",
            shift = At.Shift.AFTER,
            remap = false
        )
    )
    private void europium$evaluateCurrentGlContext(CallbackInfo ci) {
        EuropiumBootstrap.evaluateCurrentGlContext();
        EuropiumBootstrap.configureGlDebugOutput();
    }
}
