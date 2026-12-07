package org.sakus.europium.bridge.forge;

import org.sakus.europium.bridge.EuropiumBootstrap;
import org.sakus.europium.bridge.EuropiumConstants;
import org.sakus.europium.bridge.flywheel.FlywheelBackendRegistrar;
import org.sakus.europium.bridge.ui.EuropiumKeybinds;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;

/**
 * Forge 1.20.1 client entrypoint for 「ゆーろぴうむ！」.
 */
@Mod(EuropiumConstants.MOD_ID)
public final class EuropiumForgeMod {
    @SuppressWarnings("removal")
    public EuropiumForgeMod() {
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        EuropiumBootstrap.init(modId -> ModList.get().isLoaded(modId));
        FlywheelBackendRegistrar.registerIfPresent(EuropiumBootstrap.isFlywheelLoaded());
        modEventBus.addListener((RegisterKeyMappingsEvent event) -> {
            event.register(EuropiumKeybinds.OPEN_SETTINGS);
            event.register(EuropiumKeybinds.TOGGLE_SHADERS);
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) {
                EuropiumKeybinds.onClientTick(Minecraft.getInstance());
            }
        });
    }
}
