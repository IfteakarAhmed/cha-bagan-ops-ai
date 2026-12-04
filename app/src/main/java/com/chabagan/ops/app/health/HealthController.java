package com.chabagan.ops.app.health;

import com.chabagan.ops.app.store.StoreHealth;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Process liveness and readiness. Served by both the api and the worker profile. */
@RestController
public class HealthController {

    private final StoreHealth store;
    private final String profile;

    @Autowired
    public HealthController(StoreHealth store, org.springframework.core.env.Environment env) {
        this.store = store;
        String[] active = env.getActiveProfiles();
        this.profile = active.length > 0 ? String.join(",", active) : String.join(",", env.getDefaultProfiles());
    }

    public HealthController(JdbcTemplate jdbc, org.springframework.core.env.Environment env) {
        this(new StoreHealth(jdbc), env);
    }

    /** The process is up. Does not touch the database. */
    @GetMapping("/healthz")
    public Map<String, Object> healthz() {
        return Map.of("status", "UP", "profile", profile);
    }

    /**
     * Ready only when the database answers and accepts writes: the audit trail lives in it, and an execution that cannot
     * be recorded must not happen (fail closed). A reachable but read-only store is 503 with {@code mode:
     * read_only_analysis}: reads are served and labelled, executing is refused.
     */
    @GetMapping("/readyz")
    public ResponseEntity<Map<String, Object>> readyz() {
        StoreHealth.Status s = store.check();
        if (s.executionAllowed()) {
            Map<String, Object> checks = new LinkedHashMap<>();
            checks.put("database", "UP");
            checks.put("event_store", "WRITABLE");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "READY");
            body.put("profile", profile);
            body.put("checks", checks);
            body.put("execution", "allowed");
            return ResponseEntity.ok(body);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("database", s.reachable() ? "UP" : "DOWN");
        detail.put("event_store", s.reachable() ? "READ_ONLY" : "DOWN");
        detail.put("execution", "refused");
        detail.put("mode", StoreHealth.MODE_READ_ONLY);
        detail.put("cause", s.cause());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "not_ready");
        body.put("message", s.reachable() ? "The event store does not accept writes; execution is refused (read-only analysis mode)"
                : "Database is not reachable");
        body.put("detail", detail);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}
