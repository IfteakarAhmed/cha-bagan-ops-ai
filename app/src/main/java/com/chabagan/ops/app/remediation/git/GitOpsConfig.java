package com.chabagan.ops.app.remediation.git;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config/gitops.yaml as values. Nothing the Git remediation adapter decides (branch names, the CI rules, the sync
 * timeout, the trunk) is a constant in code.
 */
public record GitOpsConfig(String root, String trunk, String botName, String botEmail, String branchTemplate,
        String undoBranchTemplate, int gitTimeoutSeconds, Ci ci, Sync sync) {

    /** {@code rules} is the part of the file handed to the CI script as JSON: required keys, bounds, secret patterns. */
    public record Ci(String interpreter, String script, int timeoutSeconds, Map<String, Object> rules) {
    }

    public record Sync(int timeoutSeconds, int pollMs) {
    }

    @SuppressWarnings("unchecked")
    public static GitOpsConfig parse(Map<String, Object> root) {
        Map<String, Object> g = map(root.get("gitops"), "gitops");
        Map<String, Object> bot = map(g.get("bot"), "gitops.bot");
        Map<String, Object> ci = map(g.get("ci"), "gitops.ci");
        Map<String, Object> sync = map(g.get("sync"), "gitops.sync");
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("required_keys", ci.getOrDefault("required_keys", new ArrayList<>()));
        rules.put("bounds", ci.getOrDefault("bounds", new ArrayList<>()));
        rules.put("secrets", ci.getOrDefault("secrets", new LinkedHashMap<>()));
        for (Object b : (List<Object>) rules.get("bounds")) {
            if (!(b instanceof Map<?, ?> m) || m.get("field") == null) {
                throw new IllegalArgumentException("gitops.ci.bounds entries need a `field` pattern");
            }
        }
        return new GitOpsConfig(req(g, "root", "gitops"), str(g.get("trunk"), "main"), str(bot.get("name"), "ops-agent"),
                str(bot.get("email"), "ops-agent@example.invalid"), str(g.get("branch_template"), "revert/{incident}-{short_hash}"),
                str(g.get("undo_branch_template"), "undo/{incident}-{short_hash}"), integer(g.get("git_timeout_seconds"), 30),
                new Ci(str(ci.get("interpreter"), "python3"), req(ci, "script", "gitops.ci"), integer(ci.get("timeout_seconds"), 30), rules),
                new Sync(integer(sync.get("timeout_seconds"), 5), integer(sync.get("poll_ms"), 100)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o, String key) {
        if (o == null) {
            return new LinkedHashMap<>();
        }
        if (!(o instanceof Map<?, ?>)) {
            throw new IllegalArgumentException(key + " must be a mapping");
        }
        return (Map<String, Object>) o;
    }

    private static String req(Map<String, Object> m, String key, String where) {
        Object v = m.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new IllegalArgumentException(where + "." + key + " is required");
        }
        return v.toString();
    }

    private static String str(Object o, String dflt) {
        return o == null || o.toString().isBlank() ? dflt : o.toString();
    }

    private static int integer(Object o, int dflt) {
        if (o == null) {
            return dflt;
        }
        if (o instanceof Number n) {
            return n.intValue();
        }
        throw new IllegalArgumentException("expected a number, got " + o);
    }
}
