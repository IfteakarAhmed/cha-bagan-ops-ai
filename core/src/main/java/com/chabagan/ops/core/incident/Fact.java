package com.chabagan.ops.core.incident;

import java.time.Instant;
import java.util.Map;

/** One stored event of an incident stream, as the projection sees it. */
public record Fact(long id, String type, String actor, String role, Instant at, Map<String, Object> payload) {
}
