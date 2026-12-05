package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.core.remediation.RemediationEvent;
import com.chabagan.ops.core.remediation.RemediationOutcome.AppliedEdit;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One pull request record. The adapter moves it along BRANCHING, OPEN, CI_PASSED, MERGED, SYNCED and saves it after each
 * step; a failure after the branch exists ends it CLOSED (compensated) with the reason. Mutable on purpose: it is the
 * saga's persisted state, and the same object is saved again after every step.
 */
public final class PullRequest {

    public static final String BRANCHING = "BRANCHING";
    public static final String OPEN = "OPEN";
    public static final String CI_PASSED = "CI_PASSED";
    public static final String MERGED = "MERGED";
    public static final String SYNCED = "SYNCED";
    public static final String CLOSED = "CLOSED";
    public static final String APPLY = "apply";
    public static final String UNDO = "undo";

    String id;
    String datasetId;
    String incidentId;
    String idempotencyKey;
    String kind;
    String actionId;
    String objectRef;
    String title;
    String body;
    String branch;
    String baseBranch;
    String baseCommit;
    String targetCommit;
    String fixtureRef;
    String revertCommit;
    String mergeCommit;
    String deployedBefore;
    String deployedAfter;
    String status = BRANCHING;
    String diff;
    Map<String, Object> ci;
    Map<String, Object> failure;
    final List<RemediationEvent> events = new ArrayList<>();
    final List<AppliedEdit> changes = new ArrayList<>();
    long versionBefore;
    long versionAfter;
    Instant openedAt;
    Instant mergedAt;
    Instant syncedAt;
    Instant closedAt;

    public String id() {
        return id;
    }

    public String status() {
        return status;
    }

    public String incidentId() {
        return incidentId;
    }

    public String datasetId() {
        return datasetId;
    }

    public String branch() {
        return branch;
    }

    void event(String type, Instant at, Map<String, Object> payload) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("pr_id", id);
        p.putAll(payload);
        events.add(new RemediationEvent(type, at, p));
    }

    public String mergeStatus() {
        return switch (status) {
            case MERGED, SYNCED -> "merged";
            case CLOSED -> mergeCommit != null ? "merged_then_reverted" : "not_merged";
            default -> "not_merged";
        };
    }

    /** The pull request as the API shows it. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("kind", kind);
        m.put("incident_id", incidentId);
        m.put("action_id", actionId);
        m.put("object", objectRef);
        m.put("title", title);
        m.put("body", body);
        m.put("branch", branch);
        m.put("base_branch", baseBranch);
        m.put("status", status);
        m.put("merge_status", mergeStatus());
        Map<String, Object> commit = new LinkedHashMap<>();
        commit.put("base", baseCommit);
        commit.put("target", targetCommit);
        commit.put("target_change_event", fixtureRef);
        commit.put("revert", revertCommit);
        commit.put("merge", mergeCommit);
        m.put("commit", commit);
        m.put("diff", diff);
        m.put("ci", ci);
        Map<String, Object> sync = new LinkedHashMap<>();
        sync.put("applied", SYNCED.equals(status));
        sync.put("deployed_before", deployedBefore);
        sync.put("deployed_after", deployedAfter);
        sync.put("controller", "simulated");
        m.put("sync", sync);
        m.put("failure", failure);
        List<Map<String, Object>> ch = new ArrayList<>();
        for (AppliedEdit c : changes) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("field", c.field());
            e.put("before", c.before());
            e.put("after", c.after());
            ch.add(e);
        }
        m.put("changes", ch);
        List<Map<String, Object>> ev = new ArrayList<>();
        for (RemediationEvent e : events) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("type", e.type());
            x.put("at", e.at());
            x.put("note", e.payload().get("note"));
            ev.add(x);
        }
        m.put("events", ev);
        m.put("opened_at", openedAt);
        m.put("merged_at", mergedAt);
        m.put("synced_at", syncedAt);
        m.put("closed_at", closedAt);
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("remediation", "implemented (git)");
        labels.put("controller", "simulated");
        m.put("labels", labels);
        return m;
    }
}
