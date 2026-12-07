package org.sakus.europium.pipeline.compat;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Central pure-Java mod compatibility state registry (SPEC §9 / Phase 4 M5).
 */
public final class ModCompatHook {
    public enum CompatBehavior {
        FULL_GPU_DRIVEN,
        LAYER2_PROMOTED,
        FALLBACK_LAYER3_DYNAMIC,
        DISABLE_CLIPMAP_LOD
    }

    private final Map<String, CompatBehavior> modOverrides = new HashMap<>();

    public ModCompatHook() {
        modOverrides.put("distanthorizons", CompatBehavior.DISABLE_CLIPMAP_LOD);
        modOverrides.put("flywheel", CompatBehavior.LAYER2_PROMOTED);
        modOverrides.put("create", CompatBehavior.LAYER2_PROMOTED);
        modOverrides.put("sodium", CompatBehavior.FULL_GPU_DRIVEN);
    }

    public void registerDetectedMod(String modId, CompatBehavior behavior) {
        if (modId != null && !modId.isEmpty() && behavior != null) {
            modOverrides.put(modId.toLowerCase(), behavior);
        }
    }

    public CompatBehavior behaviorForMod(String modId) {
        if (modId == null) {
            return CompatBehavior.FALLBACK_LAYER3_DYNAMIC;
        }
        return modOverrides.getOrDefault(modId.toLowerCase(), CompatBehavior.FULL_GPU_DRIVEN);
    }

    public Map<String, CompatBehavior> allOverrides() {
        return Collections.unmodifiableMap(modOverrides);
    }
}
