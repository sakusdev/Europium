package com.irisoptimize.bridge.ui;

import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Shared keybindings and client-tick handlers for opening {@link IrisOptimizeSettingsScreen}
 * ({@code O}) and toggling shaders ({@code K}).
 */
public final class IrisOptimizeKeybinds {
    public static final String KEY_CATEGORY = "key.categories.irisoptimize";

    public static final KeyMapping OPEN_SETTINGS = new KeyMapping(
        "key.irisoptimize.open_settings",
        GLFW.GLFW_KEY_O,
        KEY_CATEGORY
    );

    public static final KeyMapping TOGGLE_SHADERS = new KeyMapping(
        "key.irisoptimize.toggle_shaders",
        GLFW.GLFW_KEY_K,
        KEY_CATEGORY
    );

    private IrisOptimizeKeybinds() {
    }

    public static void onClientTick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        while (OPEN_SETTINGS.consumeClick()) {
            if (mc.screen == null) {
                mc.setScreen(new IrisOptimizeSettingsScreen(null));
            }
        }
        while (TOGGLE_SHADERS.consumeClick()) {
            if (mc.screen == null) {
                IrisOptimizeWorldRenderer.ShaderPackApplyResult res =
                    IrisOptimizeWorldRenderer.getInstance().toggleShaderPackQuick();
                if (mc.gui != null) {
                    mc.gui.setOverlayMessage(Component.literal("[IrisOptimize] " + res.message()), false);
                }
            }
        }
    }
}
