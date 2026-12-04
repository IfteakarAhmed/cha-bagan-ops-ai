package com.chabagan.ops.app.store;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Fail closed (R5): executing needs a store that answers and accepts writes, because the audit trail is in it. When it
 * does not, execution is refused and the platform stays in a labelled read-only analysis mode. The probe reads the
 * server's own settings (default read-only, replica) so a read-only primary or a standby is caught, not just a dead
 * connection.
 */
@Component
public class StoreHealth {

    /** {@code writable} implies {@code reachable}. {@code cause} says why execution is refused. */
    public record Status(boolean reachable, boolean writable, String cause) {

        public boolean executionAllowed() {
            return reachable && writable;
        }
    }

    /** Raised where execution must stop because the store cannot take the audit record. */
    public static class Unavailable extends RuntimeException {
        private final transient Status status;

        public Unavailable(Status status) {
            super("The event store cannot record an execution (" + status.cause() + "); nothing was executed.");
            this.status = status;
        }

        public Status status() {
            return status;
        }
    }

    public static final String MODE_READ_ONLY = "read_only_analysis";
    private static final long CACHE_MS = 1_000;

    private final JdbcTemplate jdbc;
    private volatile Status cached;
    private volatile long cachedAt;

    public StoreHealth(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A fresh probe. */
    public Status check() {
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
        } catch (RuntimeException e) {
            return new Status(false, false, "database unreachable: " + e.getClass().getSimpleName());
        }
        try {
            Map<String, Object> m = jdbc.queryForMap(
                    "SELECT current_setting('default_transaction_read_only') AS ro, pg_is_in_recovery() AS recovery");
            if ("on".equals(String.valueOf(m.get("ro")))) {
                return new Status(true, false, "the database is read-only");
            }
            if (Boolean.TRUE.equals(m.get("recovery"))) {
                return new Status(true, false, "the database is a standby");
            }
            return new Status(true, true, null);
        } catch (RuntimeException e) {
            return new Status(true, false, "the write probe failed: " + e.getClass().getSimpleName());
        }
    }

    /** A probe at most one second old, for labelling reads without a query per request. */
    public Status cached() {
        long now = System.currentTimeMillis();
        Status s = cached;
        if (s == null || now - cachedAt > CACHE_MS) {
            s = check();
            cached = s;
            cachedAt = now;
        }
        return s;
    }

    /** Throws {@link Unavailable} unless the store is writable right now. */
    public void requireWritable() {
        Status s = check();
        if (!s.executionAllowed()) {
            throw new Unavailable(s);
        }
    }
}
