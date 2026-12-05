package com.chabagan.ops.core.incident;

/**
 * History event types. The first block is Section 9's list; the second block is the additions beyond the statement
 * (see docs/API-CONTRACT.md, "Additions beyond the statement").
 */
public final class EventTypes {

    private EventTypes() {
    }

    // Section 9
    public static final String INCIDENT_DETECTED = "incident_detected";
    public static final String INDICATOR_COMPUTED = "indicator_computed";
    public static final String CAUSE_ATTRIBUTED = "cause_attributed";
    public static final String CAUSE_DECLINED = "cause_declined";
    public static final String SEVERITY_CHANGED = "severity_changed";
    public static final String PLAN_PROPOSED = "plan_proposed";
    public static final String APPROVAL_REQUESTED = "approval_requested";
    public static final String ACTION_EXECUTED = "action_executed";
    public static final String ACTION_REPLAYED = "action_replayed";
    public static final String ACTION_REFUSED = "action_refused";
    public static final String RECOVERY_VERIFIED = "recovery_verified";
    public static final String INCIDENT_RESOLVED = "incident_resolved";
    public static final String INCIDENT_ESCALATED = "incident_escalated";

    // Additions
    public static final String STATUS_CHANGED = "status_changed";
    public static final String APPROVAL_DECIDED = "approval_decided";
    public static final String VERIFICATION_FAILED = "verification_failed";
    /** R6: the post-action data was too thin to claim recovery or failure; the incident stays VERIFYING. */
    public static final String VERIFICATION_INCONCLUSIVE = "verification_inconclusive";
    public static final String INCIDENT_REOPENED = "incident_reopened";
    public static final String INCIDENT_RESUMED = "incident_resumed";
    /** R5: an action was accepted and queued (outbox); nothing has been applied yet. */
    public static final String ACTION_REQUESTED = "action_requested";
    /** R5: an undo of an executed action was accepted and queued. */
    public static final String ACTION_UNDO_REQUESTED = "action_undo_requested";
    /** R5: the worker could not apply a queued action; the reason and the evidence are recorded. */
    public static final String ACTION_FAILED = "action_failed";
    /** R5: an executed action was taken back and the prior values restored. */
    public static final String ACTION_UNDONE = "action_undone";

    // Git remediation (slice B5). Produced by the Git remediation adapter, recorded by the worker, in this order.
    public static final String PR_OPENED = "pr_opened";
    public static final String CI_PASSED = "ci_passed";
    public static final String CI_FAILED = "ci_failed";
    public static final String PR_MERGED = "pr_merged";
    /** The (simulated) GitOps controller applied the merged commit: the deployed pointer moved. */
    public static final String SYNC_APPLIED = "sync_applied";
    /** The controller's desired state differs from what Git says: recorded, never overwritten; a person decides. */
    public static final String CONFIG_CONFLICT = "config_conflict";
    /** A step after the branch was created failed: the pull request was closed, the branch deleted, the state restored. */
    public static final String REMEDIATION_COMPENSATED = "remediation_compensated";

    // Agent (slice C2). Actor "agent" for steps; people for autonomy and kill-switch changes.
    public static final String AGENT_STEP = "agent_step";
    public static final String AGENT_INPUT_FLAGGED = "agent_input_flagged";
    public static final String AGENT_OUTPUT_REJECTED = "agent_output_rejected";
    public static final String AGENT_RUN_FINISHED = "agent_run_finished";
    public static final String ADAPTER_FALLBACK = "adapter_fallback";
    /** An ADVISORY language-model reading (intent, failure mode, narrative) stored beside the rules' result; it never decides. */
    public static final String AI_ASSESSMENT = "ai_assessment";
    public static final String AUTONOMY_CHANGED = "autonomy_changed";
    public static final String KILL_SWITCH_CHANGED = "kill_switch_changed";
}
