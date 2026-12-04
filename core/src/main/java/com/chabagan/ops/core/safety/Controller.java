package com.chabagan.ops.core.safety;

import java.util.List;

/** A GitOps controller from the scenario context: what it watches and whether it reverts out-of-band changes. */
public record Controller(String name, String app, String path, boolean autoSync, boolean selfHeal,
        Integer revertWithinSeconds, List<Integer> backoffSeconds) {

    /** True when the change sits under the repository path this controller watches. */
    public boolean owns(ChangeFact c) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String p = path.endsWith("/") ? path : path + "/";
        return path.equals(c.repository()) || (c.repository() != null && c.repository().startsWith(p))
                || (c.path() != null && c.path().startsWith(p));
    }
}
