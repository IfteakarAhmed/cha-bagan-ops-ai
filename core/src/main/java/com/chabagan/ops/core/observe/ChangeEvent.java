package com.chabagan.ops.core.observe;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * A change from one of the change streams (git, gitops, k8s_audit, feature_flag). {@code path} is set only for
 * events that name a repository path. {@code detail} keeps every other source field as received.
 */
public record ChangeEvent(
        String id,
        String source,
        Instant at,
        String repository,
        String path,
        Map<String, Object> detail,
        Set<String> flags) {
}
