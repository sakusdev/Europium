package org.sakus.europium.pipeline.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Minimal Render Graph DAG compiler supporting dependency resolution, topological sorting,
 * cycle detection, and dead-pass culling from sink outputs (SPEC §6).
 */
public final class RenderGraphDag {
    private final Map<String, RenderGraphPass> passesById = new LinkedHashMap<>();
    private final List<String> passOrder = new ArrayList<>();

    public RenderGraphDag addPass(RenderGraphPass pass) {
        Objects.requireNonNull(pass, "pass");
        if (passesById.containsKey(pass.id())) {
            throw new IllegalArgumentException("Duplicate pass id: " + pass.id());
        }
        passesById.put(pass.id(), pass);
        passOrder.add(pass.id());
        return this;
    }

    /**
     * Compiles the DAG into a topologically ordered list of live passes required to produce
     * {@code targetResources} or execute side-effect passes. Unused passes are culled.
     */
    public List<RenderGraphPass> compile(Set<String> targetResources) {
        Objects.requireNonNull(targetResources, "targetResources");

        // Track last writer per resource in declaration order for sequential SSA-like dependency edges.
        // Note: if a resource is written by multiple passes (e.g., depth in Pass 3a then Pass 3b),
        // subsequent writers depend on the previous writer, and readers read the latest writer prior to them.
        Map<String, String> latestWriter = new HashMap<>();
        Map<String, Set<String>> dependencies = new LinkedHashMap<>();
        Map<String, Set<String>> dependents = new LinkedHashMap<>();
        for (String id : passOrder) {
            dependencies.put(id, new LinkedHashSet<>());
            dependents.put(id, new LinkedHashSet<>());
        }

        for (String id : passOrder) {
            RenderGraphPass pass = passesById.get(id);
            for (String readRes : pass.reads()) {
                String producer = latestWriter.get(readRes);
                if (producer != null && !producer.equals(id)) {
                    dependencies.get(id).add(producer);
                    dependents.get(producer).add(id);
                }
            }
            for (String writeRes : pass.writes()) {
                String prevWriter = latestWriter.get(writeRes);
                if (prevWriter != null && !prevWriter.equals(id)) {
                    dependencies.get(id).add(prevWriter);
                    dependents.get(prevWriter).add(id);
                }
                latestWriter.put(writeRes, id);
            }
        }

        // Backward reachability from side-effect passes and final writers of targetResources
        Set<String> livePassIds = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>();
        for (String id : passOrder) {
            RenderGraphPass pass = passesById.get(id);
            if (pass.hasSideEffect()) {
                if (livePassIds.add(id)) {
                    stack.push(id);
                }
            }
        }
        for (String target : targetResources) {
            String producer = latestWriter.get(target);
            if (producer != null && livePassIds.add(producer)) {
                stack.push(producer);
            }
        }

        while (!stack.isEmpty()) {
            String cur = stack.pop();
            for (String dep : dependencies.get(cur)) {
                if (livePassIds.add(dep)) {
                    stack.push(dep);
                }
            }
        }

        return topologicalSort(livePassIds, dependencies, dependents);
    }

    /**
     * Compiles with explicit edges in addition to resource dataflow, throwing if a cycle exists.
     */
    public List<RenderGraphPass> topologicalSortAll(Map<String, Set<String>> explicitDependencies) {
        Map<String, Set<String>> deps = new LinkedHashMap<>();
        Map<String, Set<String>> rev = new LinkedHashMap<>();
        for (String id : passOrder) {
            deps.put(id, new LinkedHashSet<>());
            rev.put(id, new LinkedHashSet<>());
        }
        for (Map.Entry<String, Set<String>> entry : explicitDependencies.entrySet()) {
            String passId = entry.getKey();
            if (!passesById.containsKey(passId)) {
                throw new IllegalArgumentException("Unknown pass in explicitDependencies: " + passId);
            }
            for (String dep : entry.getValue()) {
                if (!passesById.containsKey(dep)) {
                    throw new IllegalArgumentException("Unknown dependency pass: " + dep);
                }
                if (passId.equals(dep)) {
                    throw new IllegalStateException("Self-cycle on pass: " + passId);
                }
                deps.get(passId).add(dep);
                rev.get(dep).add(passId);
            }
        }
        return topologicalSort(new HashSet<>(passOrder), deps, rev);
    }

    private List<RenderGraphPass> topologicalSort(
        Set<String> activeIds,
        Map<String, Set<String>> dependencies,
        Map<String, Set<String>> dependents
    ) {
        if (activeIds.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, Integer> declRank = new HashMap<>();
        for (int i = 0; i < passOrder.size(); i++) {
            declRank.put(passOrder.get(i), i);
        }

        List<String> ready = new ArrayList<>();
        for (String id : passOrder) {
            if (!activeIds.contains(id)) {
                continue;
            }
            int deg = 0;
            for (String dep : dependencies.get(id)) {
                if (activeIds.contains(dep)) {
                    deg++;
                }
            }
            inDegree.put(id, deg);
            if (deg == 0) {
                ready.add(id);
            }
        }

        List<RenderGraphPass> sorted = new ArrayList<>(activeIds.size());
        while (!ready.isEmpty()) {
            // Deterministic selection by declaration order
            ready.sort((a, b) -> Integer.compare(declRank.get(a), declRank.get(b)));
            String current = ready.remove(0);
            sorted.add(passesById.get(current));

            for (String next : dependents.get(current)) {
                if (!activeIds.contains(next)) {
                    continue;
                }
                int updated = inDegree.get(next) - 1;
                inDegree.put(next, updated);
                if (updated == 0) {
                    ready.add(next);
                }
            }
        }

        if (sorted.size() != activeIds.size()) {
            throw new IllegalStateException("Cycle detected in RenderGraphDag");
        }
        return Collections.unmodifiableList(sorted);
    }
}
