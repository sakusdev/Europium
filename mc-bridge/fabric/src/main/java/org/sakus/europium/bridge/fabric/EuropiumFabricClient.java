package org.sakus.europium.bridge.fabric;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.bridge.flywheel.FlywheelBackendRegistrar;
import org.sakus.europium.bridge.ui.EuropiumKeybinds;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Fabric client entrypoint for 「ゆーろぴうむ！」.
 */
public final class EuropiumFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EuropiumBootstrap.init(FabricLoader.getInstance()::isModLoaded);
        FlywheelBackendRegistrar.registerIfPresent(EuropiumBootstrap.isFlywheelLoaded());
        KeyBindingHelper.registerKeyBinding(EuropiumKeybinds.OPEN_SETTINGS);
        KeyBindingHelper.registerKeyBinding(EuropiumKeybinds.TOGGLE_SHADERS);
        ClientTickEvents.END_CLIENT_TICK.register(EuropiumKeybinds::onClientTick);
    }
}
