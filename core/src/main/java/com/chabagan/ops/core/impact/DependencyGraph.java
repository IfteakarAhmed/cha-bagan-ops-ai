package com.chabagan.ops.core.impact;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The call graph of the edge request path, read from the scenario context. {@code edge_path} is a sequence: each
 * element calls the next. A list inside a sequence is a set of parallel branches, all called by the element before
 * it; a list inside a branch is a sequence again. {@code [edge, api, [ledger, kyc, fx]]} gives edge -> api and
 * api -> ledger, kyc, fx. Directed: a failure travels from the callee to its callers, never to siblings or callees.
 */
public final class DependencyGraph {

    private final Map<String, Set<String>> callees = new LinkedHashMap<>();
    private final Map<String, Set<String>> callers = new LinkedHashMap<>();

    private DependencyGraph() {
    }

    public static DependencyGraph fromEdgePath(List<Object> edgePath) {
        DependencyGraph g = new DependencyGraph();
        if (edgePath != null) {
            g.sequence(edgePath, List.of());
        }
        return g;
    }

    /** Parses a sequence after {@code from} and returns the services its last step ends in. */
    private List<String> sequence(List<?> steps, List<String> from) {
        List<String> tails = from;
        for (Object step : steps) {
            if (step instanceof String s) {
                link(tails, s);
                tails = List.of(s);
            } else if (step instanceof List<?> branches) {
                List<String> ends = new ArrayList<>();
                for (Object b : branches) {
                    if (b instanceof String s) {
                        link(tails, s);
                        ends.add(s);
                    } else if (b instanceof List<?> seq) {
                        ends.addAll(sequence(seq, tails));
                    }
                }
                tails = ends;
            }
        }
        return tails;
    }

    private void link(List<String> from, String to) {
        callees.computeIfAbsent(to, k -> new LinkedHashSet<>());
        callers.computeIfAbsent(to, k -> new LinkedHashSet<>());
        for (String f : from) {
            callees.computeIfAbsent(f, k -> new LinkedHashSet<>()).add(to);
            callers.computeIfAbsent(to, k -> new LinkedHashSet<>()).add(f);
        }
    }

    public boolean contains(String service) {
        return service != null && callees.containsKey(service);
    }

    public Set<String> services() {
        return Collections.unmodifiableSet(callees.keySet());
    }

    /** Services that call {@code service} directly. */
    public Set<String> directCallers(String service) {
        return callers.getOrDefault(service, Set.of());
    }

    /** Every service that reaches {@code service} by calls, nearest first, with its hop count. */
    public Map<String, Integer> callersOf(String service) {
        return walk(service, callers);
    }

    /** Every service {@code service} reaches by calls (its dependencies), nearest first. */
    public Map<String, Integer> calleesOf(String service) {
        return walk(service, callees);
    }

    private static Map<String, Integer> walk(String start, Map<String, Set<String>> next) {
        Map<String, Integer> out = new LinkedHashMap<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(start);
        out.put(start, 0);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String n : next.getOrDefault(cur, Set.of())) {
                if (!out.containsKey(n)) {
                    out.put(n, out.get(cur) + 1);
                    queue.add(n);
                }
            }
        }
        out.remove(start);
        return out;
    }

    /** The call path from a caller down to {@code service}, e.g. [edge, api, ledger]; empty when none exists. */
    public List<String> pathFrom(String caller, String service) {
        Deque<List<String>> queue = new ArrayDeque<>();
        queue.add(List.of(caller));
        Set<String> seen = new LinkedHashSet<>(List.of(caller));
        while (!queue.isEmpty()) {
            List<String> p = queue.poll();
            String last = p.get(p.size() - 1);
            if (last.equals(service)) {
                return p;
            }
            for (String n : callees.getOrDefault(last, Set.of())) {
                if (seen.add(n)) {
                    List<String> q = new ArrayList<>(p);
                    q.add(n);
                    queue.add(q);
                }
            }
        }
        return List.of();
    }
}
