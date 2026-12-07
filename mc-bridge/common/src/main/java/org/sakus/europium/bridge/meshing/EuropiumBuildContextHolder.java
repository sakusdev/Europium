package org.sakus.europium.bridge.meshing;

/**
 * Duck interface implemented on Sodium's {@code ChunkBuildContext} so each meshing thread
 * (including {@code ChunkBuilder.tryStealTask} on the main thread) owns an isolated
 * {@link MeshingCaptureContext}.
 */
public interface EuropiumBuildContextHolder {
    MeshingCaptureContext europium$getCaptureContext();
}
