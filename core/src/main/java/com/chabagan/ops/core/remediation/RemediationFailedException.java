package com.chabagan.ops.core.remediation;

import java.util.List;
import java.util.Map;

/**
 * The adapter started to change things and could not finish; it has already compensated (closed the pull request,
 * deleted the branch, restored the state). {@code kind} names why (ci_failed, merge_conflict, sync_timeout, ...),
 * {@code events} are the facts it produced on the way, ending with the compensation. The incident goes to a person.
 */
public class RemediationFailedException extends RuntimeException {

    private final String kind;
    private final transient List<RemediationEvent> events;
    private final transient Map<String, Object> detail;

    public RemediationFailedException(String kind, String message, List<RemediationEvent> events, Map<String, Object> detail) {
        super(message);
        this.kind = kind;
        this.events = List.copyOf(events);
        this.detail = detail == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(detail));
    }

    public String kind() {
        return kind;
    }

    public List<RemediationEvent> events() {
        return events;
    }

    public Map<String, Object> detail() {
        return detail;
    }
}
