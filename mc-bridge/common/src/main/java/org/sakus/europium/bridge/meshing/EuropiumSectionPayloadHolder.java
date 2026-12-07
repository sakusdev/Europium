package org.sakus.europium.bridge.meshing;

/**
 * Duck interface implemented on Sodium's {@code ChunkBuildOutput} to attach and deterministically
 * free {@link SectionMeshPayload} in {@code ChunkBuildOutput.destroy()}.
 */
public interface EuropiumSectionPayloadHolder {
    void europium$setPayload(SectionMeshPayload payload);

    SectionMeshPayload europium$getPayload();

    /**
     * Transfers ownership of the attached payload to the caller and clears the holder field
     * without closing the payload.
     */
    SectionMeshPayload europium$takePayload();

    void europium$clearAndClosePayload();
}
