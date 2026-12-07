package com.irisoptimize.bridge.fabric;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.flywheel.FlywheelBackendRegistrar;
import com.irisoptimize.bridge.ui.IrisOptimizeKeybinds;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Fabric client entrypoint for 「あいりすおぷてぃまいず！」.
 */
public final class IrisOptimizeFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        IrisOptimizeBootstrap.init(FabricLoader.getInstance()::isModLoaded);
        FlywheelBackendRegistrar.registerIfPresent(IrisOptimizeBootstrap.isFlywheelLoaded());
        KeyBindingHelper.registerKeyBinding(IrisOptimizeKeybinds.OPEN_SETTINGS);
        KeyBindingHelper.registerKeyBinding(IrisOptimizeKeybinds.TOGGLE_SHADERS);
        ClientTickEvents.END_CLIENT_TICK.register(IrisOptimizeKeybinds::onClientTick);
    }
}
