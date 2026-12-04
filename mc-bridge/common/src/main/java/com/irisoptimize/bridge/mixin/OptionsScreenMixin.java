package com.irisoptimize.bridge.mixin;

import com.irisoptimize.bridge.ui.IrisOptimizeSettingsScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a compact top-right "IrisOptimize..." button to Minecraft's {@link OptionsScreen}
 * so shaderpacks and renderer toggles are always reachable without relying on Sodium GUI internals.
 */
@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin extends Screen {
    @Unique
    private Button irisoptimize$settingsButton;

    protected OptionsScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void irisoptimize$addSettingsButton(CallbackInfo ci) {
        this.irisoptimize$settingsButton = this.addRenderableWidget(
            Button.builder(
                Component.translatable("screen.irisoptimize.button"),
                btn -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new IrisOptimizeSettingsScreen(this));
                    }
                }
            ).bounds(Math.max(8, this.width - 114), 6, 106, 20).build()
        );
    }

    @Inject(method = "repositionElements", at = @At("TAIL"))
    private void irisoptimize$repositionSettingsButton(CallbackInfo ci) {
        if (this.irisoptimize$settingsButton != null) {
            this.irisoptimize$settingsButton.setX(Math.max(8, this.width - 114));
            this.irisoptimize$settingsButton.setY(6);
        }
    }
}
