package com.chabagan.ops.app.slo;

import com.chabagan.ops.app.store.EventLog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chabagan.ops.core.observe.Clock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Test helper: reads the append-only history the way a history view would. */
@Component
class EventLogProbe {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    EventLog events;
    @Autowired
    Clock clock;

    int count(String type) {
        return jdbc.queryForObject("SELECT count(*) FROM events WHERE type = ?", Integer.class, type);
    }

    JsonNode latest(String type) {
        String json = jdbc.queryForObject("""
                SELECT json_build_object('actor', actor, 'role', role, 'payload', payload)::text
                FROM events WHERE type = ? ORDER BY id DESC LIMIT 1""", String.class, type);
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A second instance reading the same file and the same history, as after a restart. */
    SloConfigService freshConfigService(String path) {
        return new SloConfigService(path, events, clock, mapper);
    }
}
