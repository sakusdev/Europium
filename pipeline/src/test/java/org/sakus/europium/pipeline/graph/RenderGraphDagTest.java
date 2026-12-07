package org.sakus.europium.pipeline.graph;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RenderGraphDagTest {

    @Test
    void sortsTopologicallyAndCullsUnusedPasses() {
        RenderGraphDag dag = new RenderGraphDag()
            .addPass(new RenderGraphPass("pass2a", Set.of(), Set.of("visible_pass1"), false, 8, 1))
            .addPass(new RenderGraphPass("unused_debug", Set.of("visible_pass1"), Set.of("debug_tex"), false, 1, 0))
            .addPass(new RenderGraphPass("pass3a", Set.of("visible_pass1"), Set.of("vbuffer", "depth"), false, 8, 0))
            .addPass(new RenderGraphPass("pass6", Set.of("vbuffer", "depth"), Set.of("hdr"), false, 8, 9))
            .addPass(new RenderGraphPass("pass9", Set.of("hdr"), Set.of("final_ldr"), true, 4, 0));

        List<RenderGraphPass> compiled = dag.compile(Set.of("final_ldr"));
        List<String> ids = compiled.stream().map(RenderGraphPass::id).toList();

        assertEquals(List.of("pass2a", "pass3a", "pass6", "pass9"), ids);
        assertFalse(ids.contains("unused_debug"));
    }

    @Test
    void handlesMultiWriterReadOrderAndRejectsCycles() {
        RenderGraphDag dag = new RenderGraphDag()
            .addPass(new RenderGraphPass("pass3a", Set.of(), Set.of("vbuffer", "depth"), false))
            .addPass(new RenderGraphPass("pass3b", Set.of(), Set.of("vbuffer", "depth"), false))
            .addPass(new RenderGraphPass("pass6", Set.of("vbuffer", "depth"), Set.of("hdr"), false));

        List<String> ids = dag.compile(Set.of("hdr")).stream().map(RenderGraphPass::id).toList();
        assertEquals(List.of("pass3a", "pass3b", "pass6"), ids);

        RenderGraphDag cyclic = new RenderGraphDag()
            .addPass(new RenderGraphPass("a", Set.of(), Set.of("x"), false))
            .addPass(new RenderGraphPass("b", Set.of(), Set.of("y"), false));

        assertThrows(
            IllegalStateException.class,
            () -> cyclic.topologicalSortAll(Map.of("a", Set.of("b"), "b", Set.of("a")))
        );
    }

    @Test
    void enforcesStageHardwareLimits() {
        assertThrows(
            IllegalArgumentException.class,
            () -> new RenderGraphPass("too_many_ssbos", Set.of(), Set.of("out"), true, 9, 0)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new RenderGraphPass("too_many_tex", Set.of(), Set.of("out"), true, 4, 17)
        );
    }
}
