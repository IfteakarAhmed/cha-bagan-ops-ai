package com.chabagan.ops.core.remediation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Which rung was chosen and why, with the reason every other rung was passed over. Stored with the plan. */
public record LadderDecision(Rung chosen, String reason, List<Considered> considered) {

    public static final String CHOSEN = "chosen";
    public static final String SKIPPED = "skipped";
    public static final String NOT_REACHED = "not_reached";

    /** One rung of the ladder and what happened to it. */
    public record Considered(String rung, String level, String outcome, String reason) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rung", rung);
            m.put("level", level);
            m.put("outcome", outcome);
            m.put("reason", reason);
            return m;
        }
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chosen", chosen.id());
        m.put("level", chosen.level());
        m.put("reason", reason);
        m.put("considered", considered.stream().map(Considered::toMap).toList());
        return m;
    }
}
