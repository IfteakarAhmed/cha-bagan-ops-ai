package com.chabagan.ops.core.incident;

/** What a role may do. The role-to-permission table is configuration (config/roles.yaml). */
public enum Permission {
    REVIEW_ATTRIBUTION, PATCH_SEVERITY, PLAN, APPROVE, EXECUTE, VERIFY, ESCALATE, RESUME, REOPEN, CLOSE, RESET, AGENT_RUN, SET_AUTONOMY, KILL_SWITCH
}
