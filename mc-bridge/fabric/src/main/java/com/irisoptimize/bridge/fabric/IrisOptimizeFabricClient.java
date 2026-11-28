package com.irisoptimize.bridge.fabric;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Fabric client entrypoint for 「あいりすおぷてぃまいず！」.
 */
public final class IrisOptimizeFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        IrisOptimizeBootstrap.init(FabricLoader.getInstance()::isModLoaded);
    }
}
