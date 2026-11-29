package com.irisoptimize.bridge.meshing;

/**
 * Duck interface implemented on Sodium's {@code ChunkBuildContext} so each meshing thread
 * (including {@code ChunkBuilder.tryStealTask} on the main thread) owns an isolated
 * {@link MeshingCaptureContext}.
 */
public interface IrisOptBuildContextHolder {
    MeshingCaptureContext irisOpt$getCaptureContext();
}
