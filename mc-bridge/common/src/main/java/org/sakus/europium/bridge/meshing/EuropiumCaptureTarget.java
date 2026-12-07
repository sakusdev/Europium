package org.sakus.europium.bridge.meshing;

/**
 * Duck interface implemented on Sodium's {@code ChunkBuildBuffers} linking {@code BlockRenderer}
 * calls back to the owning {@link ChunkBuildContext}'s {@link MeshingCaptureContext}.
 */
public interface EuropiumCaptureTarget {
    void europium$setCaptureContext(MeshingCaptureContext context);

    MeshingCaptureContext europium$getCaptureContext();
}
