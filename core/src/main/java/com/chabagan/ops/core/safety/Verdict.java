package com.chabagan.ops.core.safety;

import java.util.LinkedHashMap;
import java.util.Map;

/** One guard's answer: its name, the outcome, a short plain reason, and the evidence behind it. */
public record Verdict(String guard, Outcome outcome, String reason, Map<String, Object> evidence) {

    public Verdict {
        evidence = evidence == null ? Map.of() : evidence;
    }

    public static Verdict pass(String guard, String reason) {
        return new Verdict(guard, Outcome.PASS, reason, Map.of());
    }

    public static Verdict pass(String guard, String reason, Map<String, Object> evidence) {
        return new Verdict(guard, Outcome.PASS, reason, evidence);
    }

    public static Verdict hold(String guard, String reason, Map<String, Object> evidence) {
        return new Verdict(guard, Outcome.HOLD, reason, evidence);
    }

    public static Verdict refuse(String guard, String reason, Map<String, Object> evidence) {
        return new Verdict(guard, Outcome.REFUSE, reason, evidence);
    }

    /** Plain map for events and API bodies. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("guard", guard);
        m.put("outcome", outcome.name());
        m.put("reason", reason);
        m.put("evidence", evidence);
        return m;
    }
}
