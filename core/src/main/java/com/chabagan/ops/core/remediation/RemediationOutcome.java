package com.chabagan.ops.core.remediation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What an adapter did. {@code changes} hold the before and after of every field touched, so the prior value is never
 * lost and an undo can be derived from them. {@code alreadyApplied} is true when the same key had been applied before:
 * nothing was changed this time and the recorded changes are returned. {@code simulated} says whether the effect was
 * simulated (the simulated cluster) or implemented (a real change through Git). {@code events} are the facts the
 * adapter produced on the way (pull request opened, CI passed, merged, synced); {@code detail} describes them.
 */
public record RemediationOutcome(String result, boolean alreadyApplied, boolean simulated, String adapter,
        List<AppliedEdit> changes, long versionBefore, long versionAfter, List<RemediationEvent> events,
        Map<String, Object> detail) {

    public static final String APPLIED = "applied";
    public static final String UNDONE = "undone";

    public record AppliedEdit(String field, String before, String after) {
    }

    public RemediationOutcome {
        changes = List.copyOf(changes);
        events = events == null ? List.of() : List.copyOf(events);
        detail = detail == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }

    public RemediationOutcome(String result, boolean alreadyApplied, boolean simulated, String adapter,
            List<AppliedEdit> changes, long versionBefore, long versionAfter) {
        this(result, alreadyApplied, simulated, adapter, changes, versionBefore, versionAfter, List.of(), Map.of());
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result", result);
        m.put("adapter", adapter);
        m.put("simulated", simulated);
        m.put("label", simulated ? "simulated" : "implemented");
        m.put("already_applied", alreadyApplied);
        m.put("version_before", versionBefore);
        m.put("version_after", versionAfter);
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        for (AppliedEdit c : changes) {
            before.put(c.field(), c.before());
            after.put(c.field(), c.after());
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("field", c.field());
            e.put("before", c.before());
            e.put("after", c.after());
            list.add(e);
        }
        m.put("before", before);
        m.put("after", after);
        m.put("changes", list);
        if (!detail.isEmpty()) {
            m.put("detail", detail);
        }
        return m;
    }
}
