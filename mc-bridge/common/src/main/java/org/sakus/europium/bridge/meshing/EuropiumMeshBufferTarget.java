package org.sakus.europium.bridge.meshing;

import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;

/**
 * Links each Embeddium {@code ChunkMeshBufferBuilder} back to its owning
 * {@link EuropiumCaptureTarget} ({@code ChunkBuildBuffers}) and {@link TerrainRenderPass}.
 */
public interface EuropiumMeshBufferTarget {
    void europium$bindOwner(EuropiumCaptureTarget ownerBuffers, TerrainRenderPass ownerPass);
}
