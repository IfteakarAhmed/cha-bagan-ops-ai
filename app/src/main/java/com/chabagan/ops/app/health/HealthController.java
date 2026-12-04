package com.chabagan.ops.app.health;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Process liveness and readiness. Served by both the api and the worker profile. */
@RestController
public class HealthController {

    private final JdbcTemplate jdbc;
    private final String profile;

    public HealthController(JdbcTemplate jdbc, org.springframework.core.env.Environment env) {
        this.jdbc = jdbc;
        String[] active = env.getActiveProfiles();
        this.profile = active.length > 0 ? String.join(",", active) : String.join(",", env.getDefaultProfiles());
    }

    /** The process is up. Does not touch the database. */
    @GetMapping("/healthz")
    public Map<String, Object> healthz() {
        return Map.of("status", "UP", "profile", profile);
    }

    /** Ready only when the database answers. */
    @GetMapping("/readyz")
    public ResponseEntity<Map<String, Object>> readyz() {
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return ResponseEntity.ok(Map.of("status", "READY", "profile", profile, "checks", Map.of("database", "UP")));
        } catch (RuntimeException e) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", "not_ready");
            body.put("message", "Database is not reachable");
            body.put("detail", Map.of("database", "DOWN", "cause", e.getClass().getSimpleName()));
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        }
    }
}
