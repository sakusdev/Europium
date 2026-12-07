package org.sakus.europium.pipeline.graph;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable descriptor of a Render Graph pass (SPEC §6 + §7.2).
 */
public record RenderGraphPass(
    String id,
    Set<String> reads,
    Set<String> writes,
    boolean hasSideEffect,
    int ssboBindings,
    int computeTextureUnits
) {
    public static final int MAX_SSBO_BINDINGS_PER_STAGE = 8;
    public static final int MAX_COMPUTE_TEXTURE_UNITS = 16;

    public RenderGraphPass {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("Pass id must not be blank");
        }
        reads = Set.copyOf(Objects.requireNonNull(reads, "reads"));
        writes = Set.copyOf(Objects.requireNonNull(writes, "writes"));
        if (ssboBindings < 0 || ssboBindings > MAX_SSBO_BINDINGS_PER_STAGE) {
            throw new IllegalArgumentException(
                "Pass '" + id + "' exceeds §7.2 stage SSBO limit (0..8): " + ssboBindings
            );
        }
        if (computeTextureUnits < 0 || computeTextureUnits > MAX_COMPUTE_TEXTURE_UNITS) {
            throw new IllegalArgumentException(
                "Pass '" + id + "' exceeds §7.2 compute texture unit limit (0..16): " + computeTextureUnits
            );
        }
    }

    public RenderGraphPass(String id, Set<String> reads, Set<String> writes, boolean hasSideEffect) {
        this(id, reads, writes, hasSideEffect, 0, 0);
    }
}
