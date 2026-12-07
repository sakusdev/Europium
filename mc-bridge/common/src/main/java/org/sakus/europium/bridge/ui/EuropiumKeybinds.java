package org.sakus.europium.bridge.ui;

import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Shared keybindings and client-tick handlers for opening {@link EuropiumSettingsScreen}
 * ({@code O}) and toggling shaders ({@code K}).
 */
public final class EuropiumKeybinds {
    public static final String KEY_CATEGORY = "key.categories.europium";

    public static final KeyMapping OPEN_SETTINGS = new KeyMapping(
        "key.europium.open_settings",
        GLFW.GLFW_KEY_O,
        KEY_CATEGORY
    );

    public static final KeyMapping TOGGLE_SHADERS = new KeyMapping(
        "key.europium.toggle_shaders",
        GLFW.GLFW_KEY_K,
        KEY_CATEGORY
    );

    private EuropiumKeybinds() {
    }

    public static void onClientTick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        while (OPEN_SETTINGS.consumeClick()) {
            if (mc.screen == null) {
                mc.setScreen(new EuropiumSettingsScreen(null));
            }
        }
        while (TOGGLE_SHADERS.consumeClick()) {
            if (mc.screen == null) {
                EuropiumWorldRenderer.ShaderPackApplyResult res =
                    EuropiumWorldRenderer.getInstance().toggleShaderPackQuick();
                if (mc.gui != null) {
                    mc.gui.setOverlayMessage(Component.literal("[Europium] " + res.message()), false);
                }
            }
        }
    }
}
