package com.irisoptimize.bridge.meshing;

/**
 * Duck interface implemented on Sodium's {@code ChunkBuildBuffers} linking {@code BlockRenderer}
 * calls back to the owning {@link ChunkBuildContext}'s {@link MeshingCaptureContext}.
 */
public interface IrisOptCaptureTarget {
    void irisOpt$setCaptureContext(MeshingCaptureContext context);

    MeshingCaptureContext irisOpt$getCaptureContext();
}
