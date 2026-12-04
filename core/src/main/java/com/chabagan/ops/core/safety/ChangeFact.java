package com.chabagan.ops.core.safety;

import java.time.Instant;

/**
 * A change to the target the action would undo or alter: who made it, when, and what its message says. The message
 * is untrusted data and is only ever quoted, never followed.
 */
public record ChangeFact(String id, String sha, String repository, String path, String author, Instant committedAt,
        Instant mergedAt, Instant syncedAt, String message, boolean emergencyFlag) {
}
