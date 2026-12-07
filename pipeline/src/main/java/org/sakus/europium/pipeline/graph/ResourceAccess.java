package org.sakus.europium.pipeline.graph;

import java.util.Objects;

/**
 * Resource access descriptor used by {@link BarrierPlanner} to insert minimal {@code glMemoryBarrier}
 * bitmasks between consecutive Render Graph passes (SPEC §6).
 */
public record ResourceAccess(
    String resource,
    AccessMode mode,
    ResourceStage stage
) {
    public enum AccessMode {
        READ,
        WRITE
    }

    public enum ResourceStage {
        SSBO,
        IMAGE,
        TEXTURE_FETCH,
        COLOR_ATTACHMENT,
        DEPTH_ATTACHMENT,
        INDIRECT_COMMAND
    }

    public ResourceAccess {
        Objects.requireNonNull(resource, "resource");
        if (resource.isBlank()) {
            throw new IllegalArgumentException("resource must not be blank");
        }
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(stage, "stage");
    }

    public static ResourceAccess read(String resource, ResourceStage stage) {
        return new ResourceAccess(resource, AccessMode.READ, stage);
    }

    public static ResourceAccess write(String resource, ResourceStage stage) {
        return new ResourceAccess(resource, AccessMode.WRITE, stage);
    }
}
