package com.chabagan.ops.core.safety;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The safety gate (Chain of Responsibility). Guards run in the configured order. A refusal ends the chain at once;
 * a hold is recorded and the chain goes on, so every reason a person must look at is reported. The chain holds no
 * rule of its own: a new guard is a new class plus its name in {@code safety.chain}.
 */
public final class SafetyChain {

    private final List<Guard> guards;

    public SafetyChain(List<Guard> orderedGuards) {
        this.guards = List.copyOf(orderedGuards);
    }

    /**
     * Orders the available guards by the names in {@code order}. An unknown name, a repeated name, or an available
     * guard that is not named are all errors: a guard must never be silently skipped.
     */
    public static SafetyChain of(List<Guard> available, List<String> order) {
        Map<String, Guard> byId = new LinkedHashMap<>();
        for (Guard g : available) {
            if (byId.put(g.id(), g) != null) {
                throw new IllegalArgumentException("two guards are called '" + g.id() + "'");
            }
        }
        List<Guard> ordered = new ArrayList<>();
        for (String id : order) {
            Guard g = byId.remove(id);
            if (g == null) {
                throw new IllegalArgumentException("safety.chain names '" + id + "', which is unknown or repeated");
            }
            ordered.add(g);
        }
        if (!byId.isEmpty()) {
            throw new IllegalArgumentException("guards " + byId.keySet() + " exist but are not in safety.chain: "
                    + "place them in the chain explicitly");
        }
        return new SafetyChain(ordered);
    }

    public List<String> order() {
        return guards.stream().map(Guard::id).toList();
    }

    public Decision run(GateContext context) {
        List<Verdict> verdicts = new ArrayList<>();
        List<Verdict> holds = new ArrayList<>();
        Verdict refusal = null;
        for (Guard g : guards) {
            Verdict v = g.check(context, List.copyOf(verdicts));
            verdicts.add(v);
            if (v.outcome() == Outcome.HOLD) {
                holds.add(v);
            } else if (v.outcome() == Outcome.REFUSE) {
                refusal = v;
                break;
            }
        }
        return new Decision(List.copyOf(verdicts), refusal, List.copyOf(holds));
    }
}
