package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.safety.ChangeFact;
import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Never undo an emergency change on its own. The pattern is the scenario's declared one, else the configured fallback. */
public final class EmergencyGuard implements Guard {

    @Override
    public String id() {
        return "emergency";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        if (!c.action().rung().changesTarget()) {
            return Verdict.pass(id(), "This action changes nothing on the target.");
        }
        String p = c.emergencyPattern() != null && !c.emergencyPattern().isBlank() ? c.emergencyPattern()
                : c.config().emergency().fallbackPattern();
        Pattern pattern = p == null || p.isBlank() ? null : Pattern.compile(p);
        for (ChangeFact ch : c.changes()) {
            boolean matches = pattern != null && ch.message() != null && pattern.matcher(ch.message()).find();
            if (matches || ch.emergencyFlag()) {
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("commit", ch.sha());
                ev.put("revision", ch.id());
                ev.put("author", ch.author());
                ev.put("committed_at", ch.committedAt());
                ev.put("pattern", p);
                ev.put("message_quoted", ch.message());
                return Verdict.hold(id(), "Commit " + ch.sha() + " is an emergency change ("
                        + (matches ? "its message matches " + p : "it is flagged") + "). It is not undone automatically.", ev);
            }
        }
        return Verdict.pass(id(), "No emergency change on the target.");
    }
}
