package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.Set;

/**
 * A configuration revision (Section 10). Stays in the history unchanged whatever incident links to it. Commit,
 * merge and sync times are kept separately; {@code mergedAt} and {@code syncedAt} are null when not recorded.
 */
public record ConfigRevision(
        String id,
        String repository,
        String path,
        String objectKind,
        String objectName,
        String field,
        String previousValue,
        String currentValue,
        String commitSha,
        String author,
        Instant committedAt,
        Instant mergedAt,
        Instant syncedAt,
        String message,
        boolean emergency,
        Set<String> flags) {
}
