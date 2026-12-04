package com.chabagan.ops.core.remediation;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** The ladder as configured: rungs ordered least to most invasive. Nothing here names a service or a scenario. */
public record LadderConfig(List<Rung> rungs) {

    public LadderConfig {
        if (rungs == null || rungs.isEmpty()) {
            throw new IllegalArgumentException("the ladder needs at least one rung");
        }
        rungs = rungs.stream().sorted(Comparator.comparingInt(Rung::order)).toList();
        if (rungs.stream().noneMatch(Rung::terminal)) {
            throw new IllegalArgumentException("the ladder must end in an escalate rung (terminal: true)");
        }
        if (rungs.stream().map(Rung::id).distinct().count() != rungs.size()) {
            throw new IllegalArgumentException("rung ids must be unique");
        }
    }

    /** A rung by its action id, or by the words people use for it ("roll back" = roll_back). */
    public Optional<Rung> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String n = name.trim().toLowerCase(java.util.Locale.ROOT).replace(' ', '_').replace('-', '_');
        return rungs.stream().filter(r -> r.id().equals(n)
                || r.level().toLowerCase(java.util.Locale.ROOT).replace(' ', '_').replace('-', '_').equals(n)).findFirst();
    }

    public List<String> ids() {
        return rungs.stream().map(Rung::id).toList();
    }
}
