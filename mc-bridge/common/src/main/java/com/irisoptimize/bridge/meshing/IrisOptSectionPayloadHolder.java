package com.irisoptimize.bridge.meshing;

/**
 * Duck interface implemented on Sodium's {@code ChunkBuildOutput} to attach and deterministically
 * free {@link SectionMeshPayload} in {@code ChunkBuildOutput.destroy()}.
 */
public interface IrisOptSectionPayloadHolder {
    void irisOpt$setPayload(SectionMeshPayload payload);

    SectionMeshPayload irisOpt$getPayload();

    /**
     * Transfers ownership of the attached payload to the caller and clears the holder field
     * without closing the payload.
     */
    SectionMeshPayload irisOpt$takePayload();

    void irisOpt$clearAndClosePayload();
}
