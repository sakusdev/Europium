package com.irisoptimize.bridge.neoforge;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.IrisOptimizeConstants;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;

/**
 * NeoForge client entrypoint for 「あいりすおぷてぃまいず！」.
 */
@Mod(value = IrisOptimizeConstants.MOD_ID, dist = Dist.CLIENT)
public final class IrisOptimizeNeoForgeMod {
    public IrisOptimizeNeoForgeMod() {
        IrisOptimizeBootstrap.init(modId -> ModList.get().isLoaded(modId));
    }
}
