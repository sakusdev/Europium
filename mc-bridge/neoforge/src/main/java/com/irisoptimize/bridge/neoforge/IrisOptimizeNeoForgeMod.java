package com.irisoptimize.bridge.neoforge;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.IrisOptimizeConstants;
import com.irisoptimize.bridge.flywheel.FlywheelBackendRegistrar;
import com.irisoptimize.bridge.ui.IrisOptimizeKeybinds;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * NeoForge client entrypoint for 「あいりすおぷてぃまいず！」.
 */
@Mod(value = IrisOptimizeConstants.MOD_ID, dist = Dist.CLIENT)
public final class IrisOptimizeNeoForgeMod {
    public IrisOptimizeNeoForgeMod(IEventBus modEventBus) {
        IrisOptimizeBootstrap.init(modId -> ModList.get().isLoaded(modId));
        FlywheelBackendRegistrar.registerIfPresent(IrisOptimizeBootstrap.isFlywheelLoaded());
        modEventBus.addListener((RegisterKeyMappingsEvent event) -> {
            event.register(IrisOptimizeKeybinds.OPEN_SETTINGS);
            event.register(IrisOptimizeKeybinds.TOGGLE_SHADERS);
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) ->
            IrisOptimizeKeybinds.onClientTick(Minecraft.getInstance())
        );
    }
}
