package org.sakus.europium.bridge.meshing;

import org.sakus.europium.coregl.layout.VoxelSectionMaskLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Runtime-only helper invoked from {@code ChunkBuilderMeshingTaskMixin} to build
 * 2-level {@code SolidMask} and {@code ApproxMask} (520 B each) without polluting
 * unit-test classloading of {@link MeshingCaptureContext}.
 */
public final class VoxelMaskCaptureHelper {
    private VoxelMaskCaptureHelper() {
    }

    public static void captureSectionVoxelMasks(
        MeshingCaptureContext ctx,
        PalettedContainerRO<BlockState> blockData
    ) {
        if (ctx == null || blockData == null || !ctx.canCaptureVoxelMasks()) {
            return;
        }
        long[] solidMaskBricks = ctx.solidMaskBrickScratch();
        long[] approxMaskBricks = ctx.approxMaskBrickScratch();
        java.util.Arrays.fill(solidMaskBricks, 0L);
        java.util.Arrays.fill(approxMaskBricks, 0L);

        boolean anyOccupied = false;
        for (int y = 0; y < 16; y++) {
            int by = y >>> 2;
            int cy = y & 3;
            for (int z = 0; z < 16; z++) {
                int bz = z >>> 2;
                int cz = z & 3;
                for (int x = 0; x < 16; x++) {
                    BlockState state = blockData.get(x, y, z);
                    if (state == null || state.isAir()) {
                        continue;
                    }
                    boolean leaf = state.getBlock() instanceof LeavesBlock;
                    boolean occludes = state.canOcclude();
                    boolean solidCube = occludes
                        && !leaf
                        && state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    boolean approx = solidCube || leaf || occludes;
                    if (approx) {
                        int bx = x >>> 2;
                        int cx = x & 3;
                        int brickIdx = VoxelSectionMaskLayout.morton4x4x4(bx, by, bz);
                        long bit = 1L << VoxelSectionMaskLayout.morton4x4x4(cx, cy, cz);
                        approxMaskBricks[brickIdx] |= bit;
                        if (solidCube) {
                            solidMaskBricks[brickIdx] |= bit;
                        }
                        anyOccupied = true;
                    }
                }
            }
        }

        ctx.finalizeCapturedVoxelMasks(anyOccupied, solidMaskBricks, approxMaskBricks);
    }
}
