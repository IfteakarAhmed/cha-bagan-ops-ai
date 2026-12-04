package com.chabagan.ops.core.remediation;

import java.util.List;
import java.util.Map;

/** What the ladder policy reads: the attribution and the blast radius, as plain facts. */
public record LadderFacts(
        boolean attributed,
        String causeKind,
        String mechanism,
        String objectRef,
        String field,
        boolean hasPreviousValue,
        String scope,
        List<String> services,
        String service,
        Map<String, String> triedRungs) {

    /** Without any rung tried yet. */
    public LadderFacts(boolean attributed, String causeKind, String mechanism, String objectRef, String field,
            boolean hasPreviousValue, String scope, List<String> services, String service) {
        this(attributed, causeKind, mechanism, objectRef, field, hasPreviousValue, scope, services, service, Map.of());
    }

    /** The same facts, with the rungs already tried on this incident and why each did not work (rung id -> reason). */
    public LadderFacts withTried(Map<String, String> tried) {
        return new LadderFacts(attributed, causeKind, mechanism, objectRef, field, hasPreviousValue, scope, services, service,
                tried == null ? Map.of() : tried);
    }


    /** The target of an action that changes the cause: the object, else the failing service. */
    public String target() {
        return objectRef != null ? objectRef : service;
    }
}
