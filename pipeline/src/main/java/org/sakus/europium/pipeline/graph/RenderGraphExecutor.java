package org.sakus.europium.pipeline.graph;

import org.sakus.europium.coregl.debug.GlDebugLabels;
import org.sakus.europium.coregl.debug.GlTimestampProfiler;
import org.lwjgl.opengl.GL42C;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Executes a compiled {@link RenderGraphDag} with zero per-frame heap allocations, acquiring/releasing
 * pooled transient textures and FBOs from {@link TransientResourcePool}, issuing minimal barriers from
 * {@link BarrierPlanner} only when non-zero, and recording GPU timestamps via {@link GlTimestampProfiler}.
 */
public final class RenderGraphExecutor {
    @FunctionalInterface
    public interface PassAction {
        void execute(PassContext context);
    }

    @FunctionalInterface
    public interface BarrierDispatcher {
        void memoryBarrier(int barrierMask);
    }

    public static final class PassContext {
        private final Map<String, TransientResourcePool.PoolSlot> slotsByName;

        PassContext(Map<String, TransientResourcePool.PoolSlot> slotsByName) {
            this.slotsByName = slotsByName;
        }

        public int resourceHandle(String name) {
            TransientResourcePool.PoolSlot slot = slotsByName.get(name);
            if (slot == null) {
                throw new IllegalArgumentException("Unknown transient resource: " + name);
            }
            return slot.handle();
        }

        public TransientResourceSpec resourceSpec(String name) {
            TransientResourcePool.PoolSlot slot = slotsByName.get(name);
            if (slot == null) {
                throw new IllegalArgumentException("Unknown transient resource: " + name);
            }
            return slot.spec;
        }
    }

    private static final class CompiledPassStep {
        final String passId;
        final int barrierBeforeMask;
        final PassAction action;
        final TransientResourcePool.PoolSlot[] acquireTextures;
        final TransientResourcePool.PoolSlot[] acquireFbos;
        final TransientResourcePool.PoolSlot[][] fboAttachmentTextureSlots;
        final TransientResourcePool.PoolSlot[] releaseFbos;
        final TransientResourcePool.PoolSlot[] releaseTextures;

        CompiledPassStep(
            String passId,
            int barrierBeforeMask,
            PassAction action,
            TransientResourcePool.PoolSlot[] acquireTextures,
            TransientResourcePool.PoolSlot[] acquireFbos,
            TransientResourcePool.PoolSlot[][] fboAttachmentTextureSlots,
            TransientResourcePool.PoolSlot[] releaseFbos,
            TransientResourcePool.PoolSlot[] releaseTextures
        ) {
            this.passId = passId;
            this.barrierBeforeMask = barrierBeforeMask;
            this.action = action;
            this.acquireTextures = acquireTextures;
            this.acquireFbos = acquireFbos;
            this.fboAttachmentTextureSlots = fboAttachmentTextureSlots;
            this.releaseFbos = releaseFbos;
            this.releaseTextures = releaseTextures;
        }
    }

    private final TransientResourcePool pool;
    private final BarrierDispatcher barrierDispatcher;
    private final Map<String, TransientResourceSpec> specsByName = new HashMap<>();
    private final Map<String, TransientResourcePool.PoolSlot> slotsByName = new HashMap<>();
    private final Map<String, List<ResourceAccess>> accessesByPass = new HashMap<>();
    private final Map<String, PassAction> actionsByPass = new HashMap<>();
    private final PassContext passContext = new PassContext(slotsByName);

    private CompiledPassStep[] compiledSteps = new CompiledPassStep[0];
    private int[] compiledBarriers = new int[0];
    private boolean debugGroupsEnabled;

    public RenderGraphExecutor(TransientResourcePool pool) {
        this(pool, GL42C::glMemoryBarrier);
    }

    public RenderGraphExecutor(TransientResourcePool pool, BarrierDispatcher barrierDispatcher) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.barrierDispatcher = Objects.requireNonNull(barrierDispatcher, "barrierDispatcher");
    }

    public RenderGraphExecutor declareResource(TransientResourceSpec spec) {
        Objects.requireNonNull(spec, "spec");
        specsByName.put(spec.name(), spec);
        slotsByName.put(spec.name(), pool.register(spec));
        return this;
    }

    public RenderGraphExecutor registerPass(
        String passId,
        List<ResourceAccess> accesses,
        PassAction action
    ) {
        Objects.requireNonNull(passId, "passId");
        Objects.requireNonNull(accesses, "accesses");
        Objects.requireNonNull(action, "action");
        accessesByPass.put(passId, List.copyOf(accesses));
        actionsByPass.put(passId, action);
        return this;
    }

    /**
     * Compiles {@code dag} against {@code targetResources}, resolving pass lifetimes, barrier masks,
     * and transient pool acquire/release schedules once ahead of frame execution.
     */
    public List<RenderGraphPass> compile(RenderGraphDag dag, Set<String> targetResources) {
        Objects.requireNonNull(dag, "dag");
        Objects.requireNonNull(targetResources, "targetResources");

        List<RenderGraphPass> sortedPasses = dag.compile(targetResources);
        int passCount = sortedPasses.size();
        int[] barriers = BarrierPlanner.planBarriers(sortedPasses, accessesByPass);

        // Ensure all FBOs' attachment textures are registered and compute [firstUse, lastUse] lifetimes.
        Map<String, Integer> firstUse = new HashMap<>();
        Map<String, Integer> lastUse = new HashMap<>();

        for (int i = 0; i < passCount; i++) {
            RenderGraphPass pass = sortedPasses.get(i);
            recordPassResourceUses(pass.reads(), i, firstUse, lastUse);
            recordPassResourceUses(pass.writes(), i, firstUse, lastUse);
            List<ResourceAccess> accesses = accessesByPass.getOrDefault(pass.id(), List.of());
            for (int a = 0; a < accesses.size(); a++) {
                recordResourceUse(accesses.get(a).resource(), i, firstUse, lastUse);
            }
        }

        CompiledPassStep[] steps = new CompiledPassStep[passCount];
        for (int i = 0; i < passCount; i++) {
            RenderGraphPass pass = sortedPasses.get(i);
            List<TransientResourcePool.PoolSlot> acqTex = new ArrayList<>();
            List<TransientResourcePool.PoolSlot> acqFbo = new ArrayList<>();
            List<TransientResourcePool.PoolSlot[]> fboAttTexSlots = new ArrayList<>();
            List<TransientResourcePool.PoolSlot> relFbo = new ArrayList<>();
            List<TransientResourcePool.PoolSlot> relTex = new ArrayList<>();

            for (Map.Entry<String, Integer> entry : firstUse.entrySet()) {
                if (entry.getValue() == i) {
                    TransientResourcePool.PoolSlot slot = slotsByName.get(entry.getKey());
                    if (slot != null) {
                        if (slot.spec.kind() == TransientResourceSpec.ResourceKind.TEXTURE_2D) {
                            acqTex.add(slot);
                        } else {
                            acqFbo.add(slot);
                            List<TransientResourceSpec.AttachmentSpec> atts = slot.spec.attachments();
                            TransientResourcePool.PoolSlot[] texSlots = new TransientResourcePool.PoolSlot[atts.size()];
                            for (int a = 0; a < atts.size(); a++) {
                                String texName = atts.get(a).textureResourceName();
                                TransientResourcePool.PoolSlot texSlot = slotsByName.get(texName);
                                if (texSlot == null || texSlot.spec.kind() != TransientResourceSpec.ResourceKind.TEXTURE_2D) {
                                    throw new IllegalStateException(
                                        "FBO '" + slot.spec.name() + "' references unknown TEXTURE_2D '" + texName + "'"
                                    );
                                }
                                texSlots[a] = texSlot;
                            }
                            fboAttTexSlots.add(texSlots);
                        }
                    }
                }
            }

            for (Map.Entry<String, Integer> entry : lastUse.entrySet()) {
                if (entry.getValue() == i) {
                    TransientResourcePool.PoolSlot slot = slotsByName.get(entry.getKey());
                    if (slot != null) {
                        if (slot.spec.kind() == TransientResourceSpec.ResourceKind.FBO) {
                            relFbo.add(slot);
                        } else {
                            relTex.add(slot);
                        }
                    }
                }
            }

            PassAction action = actionsByPass.get(pass.id());
            if (action == null) {
                throw new IllegalStateException("No PassAction registered for live pass '" + pass.id() + "'");
            }

            steps[i] = new CompiledPassStep(
                pass.id(),
                barriers[i],
                action,
                acqTex.toArray(TransientResourcePool.PoolSlot[]::new),
                acqFbo.toArray(TransientResourcePool.PoolSlot[]::new),
                fboAttTexSlots.toArray(TransientResourcePool.PoolSlot[][]::new),
                relFbo.toArray(TransientResourcePool.PoolSlot[]::new),
                relTex.toArray(TransientResourcePool.PoolSlot[]::new)
            );
        }

        this.compiledSteps = steps;
        this.compiledBarriers = barriers;
        return sortedPasses;
    }

    /**
     * Executes the compiled Render Graph with zero heap allocations.
     */
    public void executeFrame(GlTimestampProfiler profilerOrNull) {
        CompiledPassStep[] steps = this.compiledSteps;
        for (int i = 0; i < steps.length; i++) {
            CompiledPassStep step = steps[i];

            for (int t = 0; t < step.acquireTextures.length; t++) {
                pool.acquireTexture(step.acquireTextures[t]);
            }
            for (int f = 0; f < step.acquireFbos.length; f++) {
                TransientResourcePool.PoolSlot fboSlot = step.acquireFbos[f];
                TransientResourcePool.PoolSlot[] texSlots = step.fboAttachmentTextureSlots[f];
                for (int a = 0; a < texSlots.length; a++) {
                    fboSlot.scratchTextureHandles[a] = texSlots[a].handle();
                }
                pool.acquireFramebuffer(fboSlot, fboSlot.scratchTextureHandles);
            }

            if (step.barrierBeforeMask != 0) {
                barrierDispatcher.memoryBarrier(step.barrierBeforeMask);
            }

            int timerHandle = profilerOrNull != null ? profilerOrNull.beginPass(step.passId) : -1;
            boolean pushedGroup = debugGroupsEnabled;
            if (pushedGroup) {
                GlDebugLabels.pushGroup(i + 1, step.passId);
            }
            try {
                step.action.execute(passContext);
            } finally {
                if (pushedGroup) {
                    GlDebugLabels.popGroup();
                }
                if (profilerOrNull != null && timerHandle >= 0) {
                    profilerOrNull.endPass(timerHandle);
                }
                for (int f = 0; f < step.releaseFbos.length; f++) {
                    pool.releaseFramebuffer(step.releaseFbos[f]);
                }
                for (int t = 0; t < step.releaseTextures.length; t++) {
                    pool.releaseTexture(step.releaseTextures[t]);
                }
            }
        }
    }

    public void setDebugGroupsEnabled(boolean debugGroupsEnabled) {
        this.debugGroupsEnabled = debugGroupsEnabled;
    }

    public boolean isDebugGroupsEnabled() {
        return debugGroupsEnabled;
    }

    public int compiledPassCount() {
        return compiledSteps.length;
    }

    public int barrierBeforePass(int passIndex) {
        return compiledBarriers[passIndex];
    }

    private void recordPassResourceUses(
        Set<String> resources,
        int passIndex,
        Map<String, Integer> firstUse,
        Map<String, Integer> lastUse
    ) {
        for (String res : resources) {
            recordResourceUse(res, passIndex, firstUse, lastUse);
        }
    }

    private void recordResourceUse(
        String resource,
        int passIndex,
        Map<String, Integer> firstUse,
        Map<String, Integer> lastUse
    ) {
        firstUse.merge(resource, passIndex, Math::min);
        lastUse.merge(resource, passIndex, Math::max);

        TransientResourceSpec spec = specsByName.get(resource);
        if (spec != null && spec.kind() == TransientResourceSpec.ResourceKind.FBO) {
            List<TransientResourceSpec.AttachmentSpec> atts = spec.attachments();
            for (int i = 0; i < atts.size(); i++) {
                String texName = atts.get(i).textureResourceName();
                firstUse.merge(texName, passIndex, Math::min);
                lastUse.merge(texName, passIndex, Math::max);
            }
        }
    }
}
