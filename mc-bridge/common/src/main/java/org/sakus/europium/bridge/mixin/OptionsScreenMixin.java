package org.sakus.europium.bridge.mixin;

import org.sakus.europium.bridge.ui.EuropiumSettingsScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a compact top-right "Europium..." button to Minecraft's {@link OptionsScreen}
 * so shaderpacks and renderer toggles are always reachable without relying on Sodium GUI internals.
 */
@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin extends Screen {
    protected OptionsScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void europium$addSettingsButton(CallbackInfo ci) {
        this.addRenderableWidget(
            Button.builder(
                Component.translatable("screen.europium.button"),
                btn -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new EuropiumSettingsScreen(this));
                    }
                }
            ).bounds(Math.max(8, this.width - 114), 6, 106, 20).build()
        );
    }
}
