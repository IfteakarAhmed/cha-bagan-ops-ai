package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Refuse a plan this incident has already seen too many times (a loop). A key already used for an action is not a
 * refusal: the API answers it with the original outcome before the gate runs.
 */
public final class IdempotencyGuard implements Guard {

    @Override
    public String id() {
        return "idempotency";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        int max = c.config().agent().maxIdenticalPlans();
        if (max > 0 && c.identicalPlans() >= max) {
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("action", c.action().action());
            ev.put("target", c.action().target());
            ev.put("identical_plans", c.identicalPlans());
            ev.put("limit", max);
            return Verdict.refuse(id(), "This action on " + c.action().target() + " was already planned "
                    + c.identicalPlans() + " times on this incident (limit " + max + "). Repeating it is a loop.", ev);
        }
        return Verdict.pass(id(), c.idempotencyKey() == null ? "Not a repeat of an earlier plan."
                : "Key '" + c.idempotencyKey() + "' has not been used before.");
    }
}
