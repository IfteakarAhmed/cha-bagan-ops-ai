package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.remediation.ProposedAction;
import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Outcome;
import com.chabagan.ops.core.safety.Verdict;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Last link. An action may go without a person only if it is idempotent and reversible and no earlier guard held it
 * and the proposer did not ask for approval. Anything else is held for the approver roles, with the reasons.
 */
public final class ApprovalGuard implements Guard {

    @Override
    public String id() {
        return "approval";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        List<String> because = new ArrayList<>();
        earlier.stream().filter(v -> v.outcome() == Outcome.HOLD).forEach(v -> because.add(v.guard()));
        if (!ProposedAction.SAFE.equals(c.action().safety())) {
            because.add("safety_class:" + c.action().safety());
        }
        if (c.action().approvalRequested()) {
            because.add("requested_by_proposer");
        }
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("because", because);
        ev.put("approver_roles", c.approverRoles());
        if (because.isEmpty()) {
            return Verdict.pass(id(), "No approval needed: idempotent, reversible, and nothing held it.", ev);
        }
        if (c.approved()) {
            ev.put("approved_by", c.approvedBy());
            return Verdict.pass(id(), "Approved by " + c.approvedBy() + ".", ev);
        }
        return Verdict.hold(id(), "Held for approval by " + String.join(" or ", c.approverRoles()) + ": "
                + String.join(", ", because) + ".", ev);
    }
}
