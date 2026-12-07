package com.irisoptimize.bridge.flywheel;

import com.irisoptimize.bridge.IrisOptimizeBootstrap;
import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import com.irisoptimize.pipeline.layer2.Layer2InstanceManager;
import dev.engine_room.flywheel.api.backend.Backend;
import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelAccessor;

import java.util.function.Supplier;

/**
 * Flywheel {@code 1.0.7} custom {@link Backend} routing Create / kinetic instanced visuals into
 * {@link Layer2InstanceManager} GPU-driven buffers (SPEC §4.4 / Phase 4 M5).
 */
public final class IrisOptimizeFlywheelBackend {
    public static final ResourceLocation BACKEND_ID =
        ResourceLocation.fromNamespaceAndPath("irisoptimize", "gpu_driven");

    private IrisOptimizeFlywheelBackend() {
    }

    public static Backend createAndRegister(Supplier<Layer2InstanceManager> layer2Supplier) {
        return SimpleBackend.builder()
            .engineFactory((LevelAccessor level) -> new IrisOptimizeFlywheelEngine(layer2Supplier))
            .priority(2000)
            .supported(() -> IrisOptimizeBootstrap.isActiveGl46()
                && IrisOptimizeWorldRenderer.getInstance().isLayer2EnabledForFlywheel())
            .register(BACKEND_ID);
    }

    public static Engine createEngineDirect(Supplier<Layer2InstanceManager> layer2Supplier) {
        return new IrisOptimizeFlywheelEngine(layer2Supplier);
    }
}
