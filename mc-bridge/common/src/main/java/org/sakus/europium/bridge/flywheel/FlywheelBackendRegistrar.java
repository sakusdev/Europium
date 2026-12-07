package org.sakus.europium.bridge.flywheel;

import org.sakus.europium.bridge.EuropiumConstants;
import org.sakus.europium.bridge.render.EuropiumWorldRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated Flywheel registration helper invoked only when the {@code flywheel} mod is present,
 * preventing any premature classloading of {@code dev.engine_room.flywheel.*} in non-Flywheel installs.
 */
public final class FlywheelBackendRegistrar {
    private static final Logger LOGGER = LoggerFactory.getLogger(EuropiumConstants.MOD_NAME);
    private static volatile boolean registered;

    private FlywheelBackendRegistrar() {
    }

    public static void registerIfPresent(boolean flywheelLoaded) {
        if (!flywheelLoaded || registered) {
            return;
        }
        try {
            EuropiumFlywheelBackend.createAndRegister(
                () -> EuropiumWorldRenderer.getInstance().getLayer2Manager()
            );
            registered = true;
            LOGGER.info("Registered Flywheel 1.0.7 backend '{}' (priority=2000)", EuropiumFlywheelBackend.BACKEND_ID);
        } catch (Throwable t) {
            LOGGER.warn("Failed to register Flywheel backend '{}': {}", EuropiumFlywheelBackend.BACKEND_ID, t.getMessage());
        }
    }
}
