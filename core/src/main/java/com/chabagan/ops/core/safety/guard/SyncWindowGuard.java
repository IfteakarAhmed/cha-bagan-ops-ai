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
 * A sync window that stops the owning controller syncing is not a reason to refuse; the proposal waits for a
 * human, because the fix must be in Git before the window ends or self-heal will revert it. Never refuses.
 */
public final class SyncWindowGuard implements Guard {

    @Override
    public String id() {
        return "sync_window";
    }

    @Override
    public Verdict check(GateContext c, List<Verdict> earlier) {
        for (Controller k : GitOpsView.owners(c)) {
            var block = GitOpsView.blockedNow(k, c.syncWindows(), c.now());
            if (block.isEmpty()) {
                continue;
            }
            var b = block.get();
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("controller", k.name());
            ev.put("app", k.app());
            ev.put("kind", b.window() == null ? "allow" : b.window().kind());
            ev.put("why", b.why());
            String until = "";
            if (b.open() != null && b.open().end() != null) {
                ev.put("opened_at", b.open().start());
                ev.put("ends_at", b.open().end());
                ev.put("ends_at_local", GitOpsView.local(b.open().end(), b.window()));
                until = " until " + GitOpsView.local(b.open().end(), b.window());
            }
            if (b.window() != null) {
                ev.put("schedule", b.window().schedule());
                ev.put("duration", b.window().duration());
                ev.put("manual_sync_allowed", b.window().manualSync());
            }
            return Verdict.hold(id(), "Syncs of " + k.name() + " are blocked" + until
                    + ". The fix waits; it must be in Git before they resume, or self-heal reverts it.", ev);
        }
        return Verdict.pass(id(), "No sync window affects the target.");
    }
}
