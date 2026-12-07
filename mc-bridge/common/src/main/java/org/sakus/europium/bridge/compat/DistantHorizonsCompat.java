package org.sakus.europium.bridge.compat;

import java.util.Objects;
import java.util.function.Predicate;

/**
 * Soft-compatibility detector for Distant Horizons (SPEC M7).
 * When Distant Horizons is present, Voxel Clipmaps are automatically disabled while keeping
 * the core OpenGL 4.6 V-Buffer renderer active.
 */
public final class DistantHorizonsCompat {
    public static final String DISTANT_HORIZONS_MOD_ID = "distanthorizons";

    private final boolean distantHorizonsPresent;

    public DistantHorizonsCompat(Predicate<String> modLoadedCheck) {
        Objects.requireNonNull(modLoadedCheck, "modLoadedCheck");
        this.distantHorizonsPresent = modLoadedCheck.test(DISTANT_HORIZONS_MOD_ID);
    }

    public boolean isDistantHorizonsLoaded() {
        return distantHorizonsPresent;
    }

    public boolean shouldEnableVoxelClipmaps() {
        return !distantHorizonsPresent;
    }
}
