package org.sakus.europium.bridge.neoforge;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.bridge.EuropiumConstants;
import org.sakus.europium.bridge.flywheel.FlywheelBackendRegistrar;
import org.sakus.europium.bridge.ui.EuropiumKeybinds;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * NeoForge client entrypoint for 「ゆーろぴうむ！」.
 */
@Mod(value = EuropiumConstants.MOD_ID, dist = Dist.CLIENT)
public final class EuropiumNeoForgeMod {
    public EuropiumNeoForgeMod(IEventBus modEventBus) {
        EuropiumBootstrap.init(modId -> ModList.get().isLoaded(modId));
        FlywheelBackendRegistrar.registerIfPresent(EuropiumBootstrap.isFlywheelLoaded());
        modEventBus.addListener((RegisterKeyMappingsEvent event) -> {
            event.register(EuropiumKeybinds.OPEN_SETTINGS);
            event.register(EuropiumKeybinds.TOGGLE_SHADERS);
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) ->
            EuropiumKeybinds.onClientTick(Minecraft.getInstance())
        );
    }
}
