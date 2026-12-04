package com.chabagan.ops.core.slo;

import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.slo.SloConfig.ExclusionRule;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Builds a Specification from a rule's {@code match} block. All keys must hold (AND). An unknown key is a
 * configuration error, never ignored: a rule that silently matches everything would corrupt the indicator.
 */
public final class ExclusionFactory {

    private ExclusionFactory() {
    }

    public static Exclusion create(ExclusionRule rule) {
        List<Predicate<RequestObservation>> all = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        if (rule.match() == null || rule.match().isEmpty()) {
            throw new IllegalArgumentException("exclusion '" + rule.id() + "' has no match conditions");
        }
        for (Map.Entry<String, Object> e : rule.match().entrySet()) {
            switch (e.getKey()) {
                case "is_canary" -> {
                    boolean want = bool(rule, e);
                    all.add(r -> r.canary() == want);
                    parts.add("is_canary = " + want);
                }
                case "mesh_rejected" -> {
                    boolean want = bool(rule, e);
                    all.add(r -> r.meshRejected() == want);
                    parts.add("mesh_rejected = " + want);
                }
                case "attempt_number_gt" -> {
                    int n = integer(rule, e);
                    all.add(r -> r.attemptNumber() > n);
                    parts.add("attempt_number > " + n);
                }
                default -> throw new IllegalArgumentException(
                        "exclusion '" + rule.id() + "': unsupported match key '" + e.getKey() + "'");
            }
        }
        String description = rule.description() != null && !rule.description().isBlank()
                ? rule.description() : String.join(" and ", parts);
        return new Exclusion() {
            @Override
            public String id() {
                return rule.id();
            }

            @Override
            public boolean matches(RequestObservation request) {
                for (Predicate<RequestObservation> p : all) {
                    if (!p.test(request)) {
                        return false;
                    }
                }
                return true;
            }

            @Override
            public String describe() {
                return description;
            }
        };
    }

    private static boolean bool(ExclusionRule rule, Map.Entry<String, Object> e) {
        if (e.getValue() instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("exclusion '" + rule.id() + "': '" + e.getKey() + "' must be true or false");
    }

    private static int integer(ExclusionRule rule, Map.Entry<String, Object> e) {
        if (e.getValue() instanceof Number n) {
            return n.intValue();
        }
        throw new IllegalArgumentException("exclusion '" + rule.id() + "': '" + e.getKey() + "' must be a number");
    }
}
