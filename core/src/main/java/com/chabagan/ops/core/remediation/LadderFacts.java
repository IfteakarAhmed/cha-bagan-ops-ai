package com.chabagan.ops.core.remediation;

import java.util.List;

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
        String service) {

    /** The target of an action that changes the cause: the object, else the failing service. */
    public String target() {
        return objectRef != null ? objectRef : service;
    }
}
