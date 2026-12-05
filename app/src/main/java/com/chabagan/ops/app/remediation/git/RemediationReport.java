package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.app.remediation.RemediationSelector;
import com.chabagan.ops.app.store.EventLog;
import com.chabagan.ops.app.store.IncidentProjector;
import com.chabagan.ops.core.incident.EventTypes;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * What the API says about the remediation of one incident: the pull requests (id, branch, commits, diff of the revert, CI
 * result, merge status, sync) and the evidence labels. The labels are read from what actually happened (the recorded
 * outcome of the executed action and the recorded verification), never from configuration:
 * remediation = implemented (git) or simulated (cluster); controller = simulated; verification = measured or simulated.
 */
@Service
public class RemediationReport {

    private final PullRequestStore prs;
    private final EventLog events;
    private final RemediationSelector selector;

    public RemediationReport(PullRequestStore prs, EventLog events, RemediationSelector selector) {
        this.prs = prs;
        this.events = events;
        this.selector = selector;
    }

    /** The full report of GET /incidents/{id}/remediation. */
    public Map<String, Object> full(String incidentId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident_id", incidentId);
        out.put("configured_adapter", selector.current().name());
        out.put("labels", labels(incidentId));
        List<Map<String, Object>> list = new ArrayList<>();
        for (PullRequest pr : prs.byIncident(incidentId)) {
            list.add(pr.toMap());
        }
        out.put("pull_requests", list);
        out.put("note", list.isEmpty() ? "No pull request: either the git adapter was not the configured adapter when the action ran, "
                + "or no action has been executed. Cluster rungs (marker actions) are simulated and never open a pull request." : null);
        return out;
    }

    /** The short form embedded in GET /incidents/{id}. */
    public Map<String, Object> summary(String incidentId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("labels", labels(incidentId));
        List<Map<String, Object>> list = new ArrayList<>();
        for (PullRequest pr : prs.byIncident(incidentId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", pr.id());
            m.put("kind", pr.kind);
            m.put("branch", pr.branch());
            m.put("status", pr.status());
            m.put("merge_status", pr.mergeStatus());
            m.put("revert_commit", pr.revertCommit);
            m.put("ci_passed", pr.ci == null ? null : pr.ci.get("passed"));
            m.put("synced", PullRequest.SYNCED.equals(pr.status()));
            list.add(m);
        }
        out.put("pull_requests", list);
        out.put("href", "/incidents/" + incidentId + "/remediation");
        return out;
    }

    private Map<String, Object> labels(String incidentId) {
        JsonNode executed = null;
        JsonNode verification = null;
        for (EventLog.Stored e : events.stream(IncidentProjector.stream(incidentId))) {
            switch (e.type()) {
                case EventTypes.ACTION_EXECUTED -> executed = e.payload();
                case EventTypes.RECOVERY_VERIFIED, EventTypes.VERIFICATION_FAILED, EventTypes.VERIFICATION_INCONCLUSIVE -> verification = e.payload();
                default -> { }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        if (executed == null) {
            m.put("remediation", "not executed");
            m.put("controller", "n/a");
        } else {
            JsonNode o = executed.path("outcome");
            boolean simulated = o.path("simulated").asBoolean(true);
            String adapter = o.path("adapter").asText("?");
            m.put("remediation", simulated ? "simulated (" + adapter + " cluster)" : "implemented (" + adapter + ")");
            m.put("controller", simulated ? "n/a" : "simulated");
        }
        if (verification == null) {
            m.put("verification", "not yet verified");
        } else {
            m.put("verification", verification.path("method").asText("?") + " (" + verification.path("status").asText("?") + ")");
        }
        m.put("meaning", "implemented = a real change in a real git repository (branch, revert, pull request, CI, merge); simulated = a "
                + "stand-in (the cluster, the GitOps controller's pointer file, or a verification number the fixture has no data for); "
                + "measured = recomputed from telemetry after the change. See docs/RULES-OF-EVIDENCE.md.");
        return m;
    }
}
