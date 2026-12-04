package com.chabagan.ops.core.remediation;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What an adapter did. {@code changes} hold the before and after of every field touched, so the prior value is never
 * lost and an undo can be derived from them. {@code alreadyApplied} is true when the same key had been applied before:
 * nothing was changed this time and the recorded changes are returned.
 */
public record RemediationOutcome(String result, boolean alreadyApplied, boolean simulated, String adapter,
        List<AppliedEdit> changes, long versionBefore, long versionAfter) {

    public static final String APPLIED = "applied";
    public static final String UNDONE = "undone";

    public record AppliedEdit(String field, String before, String after) {
    }

    public RemediationOutcome {
        changes = List.copyOf(changes);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result", result);
        m.put("adapter", adapter);
        m.put("simulated", simulated);
        m.put("already_applied", alreadyApplied);
        m.put("version_before", versionBefore);
        m.put("version_after", versionAfter);
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        List<Map<String, Object>> list = new java.util.ArrayList<>();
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
        return m;
    }
}
