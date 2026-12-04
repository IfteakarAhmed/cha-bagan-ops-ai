package com.chabagan.ops.core.safety.guard;

import com.chabagan.ops.core.safety.Controller;
import com.chabagan.ops.core.safety.GateContext;
import com.chabagan.ops.core.safety.GitOpsView;
import com.chabagan.ops.core.safety.Guard;
import com.chabagan.ops.core.safety.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Refuse a direct fix on an object a self-healing GitOps controller owns: it would be reverted. A controller whose
 * syncs are blocked right now (an open deny window) is not contending, so the action is not refused for it.
 */
public final class SelfHealOwnerGuard implements Guard {

    @Override
    public String id() {
        return "self_heal_owner";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        List<Controller> owners = GitOpsView.owners(c);
        if (owners.isEmpty()) {
            return Verdict.pass(id(), "No self-healing controller owns the target.");
        }
        for (Controller k : owners) {
            if (GitOpsView.blockedNow(k, c.syncWindows(), c.now()).isPresent()) {
                continue;
            }
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("controller", k.name());
            ev.put("app", k.app());
            ev.put("path", k.path());
            ev.put("self_heal", true);
            ev.put("auto_sync", k.autoSync());
            ev.put("revert_within_seconds", k.revertWithinSeconds());
            ev.put("self_heal_backoff_seconds", k.backoffSeconds());
            ev.put("target", c.action().target());
            ev.put("evidence", c.gitopsEvidence());
            ev.put("predicted_flap", c.predictedFlap());
            String within = k.revertWithinSeconds() == null ? "" : " within " + k.revertWithinSeconds() + " s";
            return Verdict.refuse(id(), k.name() + " (" + k.app() + ") has self-heal on for " + k.path()
                    + " and reverts out-of-band changes" + within + ". A direct fix would be undone.", ev);
        }
        Controller k = owners.get(0);
        return Verdict.pass(id(), k.name() + " has self-heal on, but its syncs are blocked now, so it will not revert.");
    }
}
