package com.chabagan.ops.core.impact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The call graph from an edge path with nested parallel branches. Invented service names. */
class DependencyGraphTest {

    private static final List<Object> PATH = List.of("edge", "front", List.of("store", "auth", "rates"));

    @Test
    void parallelBranchesAreCalledByTheServiceBeforeThem() {
        DependencyGraph g = DependencyGraph.fromEdgePath(PATH);
        assertEquals(Set.of("front"), g.directCallers("store"));
        assertEquals(Set.of("edge"), g.directCallers("front"));
        assertEquals(Set.of("store", "auth", "rates", "front", "edge"), g.services());
    }

    @Test
    void aFailureReachesCallersNeverSiblingsOrDependencies() {
        DependencyGraph g = DependencyGraph.fromEdgePath(PATH);
        Map<String, Integer> callers = g.callersOf("store");
        assertEquals(Map.of("front", 1, "edge", 2), callers);
        assertFalse(callers.containsKey("auth"));
        assertEquals(Map.of("store", 1, "auth", 1, "rates", 1), g.calleesOf("front"));
        assertTrue(g.calleesOf("store").isEmpty());
        assertEquals(List.of("edge", "front", "store"), g.pathFrom("edge", "store"));
        assertTrue(g.pathFrom("auth", "store").isEmpty());
    }

    @Test
    void aListInsideABranchIsASequenceAndBranchesJoinAgain() {
        DependencyGraph g = DependencyGraph.fromEdgePath(List.of("a", "b", List.of("c", List.of("d", "e")), "f"));
        assertEquals(Set.of("b"), g.directCallers("c"));
        assertEquals(Set.of("b"), g.directCallers("d"));
        assertEquals(Set.of("d"), g.directCallers("e"));
        assertEquals(Set.of("c", "e"), g.directCallers("f"));
        assertEquals(Set.of("c", "e", "d", "b", "a"), g.callersOf("f").keySet());
        assertFalse(g.callersOf("c").containsKey("d"));
    }

    @Test
    void unknownServicesAreNotInTheGraph() {
        DependencyGraph g = DependencyGraph.fromEdgePath(PATH);
        assertFalse(g.contains("store-cache"));
        assertTrue(g.callersOf("store-cache").isEmpty());
        assertTrue(DependencyGraph.fromEdgePath(null).services().isEmpty());
    }
}
