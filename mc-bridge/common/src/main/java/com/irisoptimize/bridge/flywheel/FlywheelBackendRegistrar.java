package com.irisoptimize.bridge.flywheel;

import com.irisoptimize.bridge.IrisOptimizeConstants;
import com.irisoptimize.bridge.render.IrisOptimizeWorldRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated Flywheel registration helper invoked only when the {@code flywheel} mod is present,
 * preventing any premature classloading of {@code dev.engine_room.flywheel.*} in non-Flywheel installs.
 */
public final class FlywheelBackendRegistrar {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisOptimizeConstants.MOD_NAME);
    private static volatile boolean registered;

    private FlywheelBackendRegistrar() {
    }

    public static void registerIfPresent(boolean flywheelLoaded) {
        if (!flywheelLoaded || registered) {
            return;
        }
        try {
            IrisOptimizeFlywheelBackend.createAndRegister(
                () -> IrisOptimizeWorldRenderer.getInstance().getLayer2Manager()
            );
            registered = true;
            LOGGER.info("Registered Flywheel 1.0.7 backend '{}' (priority=2000)", IrisOptimizeFlywheelBackend.BACKEND_ID);
        } catch (Throwable t) {
            LOGGER.warn("Failed to register Flywheel backend '{}': {}", IrisOptimizeFlywheelBackend.BACKEND_ID, t.getMessage());
        }
    }
}
