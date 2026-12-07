package org.sakus.europium.pipeline.graph;

import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Plans minimal {@code glMemoryBarrier} bitmasks across topologically sorted Render Graph passes
 * (SPEC §6).
 *
 * <p>OpenGL 4.6 rules modeled here:
 * <ul>
 *   <li>Shader incoherent writes ({@link ResourceAccess.ResourceStage#SSBO}, {@link ResourceAccess.ResourceStage#IMAGE})
 *       require an explicit barrier bit matching how subsequent passes consume the resource.</li>
 *   <li>Framebuffer ROP writes ({@link ResourceAccess.ResourceStage#COLOR_ATTACHMENT},
 *       {@link ResourceAccess.ResourceStage#DEPTH_ATTACHMENT}) are implicitly coherent with subsequent
 *       framebuffer operations and texture fetches, requiring {@code 0} barrier bits.</li>
 *   <li>Once a barrier bit has been emitted after a write, subsequent passes reading via the same
 *       already-synchronized stage require {@code 0} additional barriers until another incoherent write occurs.</li>
 * </ul>
 */
public final class BarrierPlanner {
    private BarrierPlanner() {
    }

    private static final class ResourceState {
        boolean hasPendingIncoherentWrite;
        int synchronizedConsumerBits;
    }

    /**
     * Computes an array {@code barriers} of length {@code sortedPasses.size()}, where {@code barriers[i]}
     * is the minimal {@code glMemoryBarrier} bitmask to execute immediately before pass {@code i}
     * ({@code 0} when no barrier is required).
     */
    public static int[] planBarriers(
        List<RenderGraphPass> sortedPasses,
        Map<String, List<ResourceAccess>> accessesByPass
    ) {
        Objects.requireNonNull(sortedPasses, "sortedPasses");
        Objects.requireNonNull(accessesByPass, "accessesByPass");

        int passCount = sortedPasses.size();
        int[] barriers = new int[passCount];
        Map<String, ResourceState> states = new HashMap<>();

        for (int i = 0; i < passCount; i++) {
            RenderGraphPass pass = sortedPasses.get(i);
            List<ResourceAccess> accesses = accessesByPass.getOrDefault(pass.id(), List.of());

            int passBarrierMask = 0;
            for (int a = 0; a < accesses.size(); a++) {
                ResourceAccess access = accesses.get(a);
                ResourceState state = states.get(access.resource());
                if (state != null && state.hasPendingIncoherentWrite) {
                    int requiredBit = barrierBitForConsumerStage(access.stage());
                    if ((state.synchronizedConsumerBits & requiredBit) == 0) {
                        passBarrierMask |= requiredBit;
                    }
                }
            }
            barriers[i] = passBarrierMask;

            // Any emitted barrier satisfies matching consumer bits across all pending incoherent resources.
            if (passBarrierMask != 0) {
                for (ResourceState state : states.values()) {
                    if (state.hasPendingIncoherentWrite) {
                        state.synchronizedConsumerBits |= passBarrierMask;
                    }
                }
            }

            // Record writes performed by this pass.
            for (int a = 0; a < accesses.size(); a++) {
                ResourceAccess access = accesses.get(a);
                if (access.mode() == ResourceAccess.AccessMode.WRITE) {
                    ResourceState state = states.computeIfAbsent(access.resource(), k -> new ResourceState());
                    if (isIncoherentWriteStage(access.stage())) {
                        state.hasPendingIncoherentWrite = true;
                        state.synchronizedConsumerBits = 0;
                    } else {
                        // ROP color/depth writes establish coherent raster order.
                        state.hasPendingIncoherentWrite = false;
                        state.synchronizedConsumerBits = 0;
                    }
                }
            }
        }
        return barriers;
    }

    public static int barrierBitForConsumerStage(ResourceAccess.ResourceStage stage) {
        return switch (stage) {
            case SSBO -> GL43C.GL_SHADER_STORAGE_BARRIER_BIT;
            case IMAGE -> GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT;
            case TEXTURE_FETCH -> GL42C.GL_TEXTURE_FETCH_BARRIER_BIT;
            case COLOR_ATTACHMENT, DEPTH_ATTACHMENT -> GL42C.GL_FRAMEBUFFER_BARRIER_BIT;
            case INDIRECT_COMMAND -> GL42C.GL_COMMAND_BARRIER_BIT;
        };
    }

    public static boolean isIncoherentWriteStage(ResourceAccess.ResourceStage stage) {
        return stage == ResourceAccess.ResourceStage.SSBO || stage == ResourceAccess.ResourceStage.IMAGE;
    }
}
