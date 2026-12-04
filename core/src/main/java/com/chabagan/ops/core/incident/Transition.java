package com.chabagan.ops.core.incident;

/** One legal status change. */
public record Transition(IncidentStatus from, IncidentStatus to, Trigger trigger) {
}
