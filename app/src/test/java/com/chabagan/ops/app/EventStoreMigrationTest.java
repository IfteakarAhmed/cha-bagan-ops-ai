package com.chabagan.ops.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Needs the compose database: {@code docker compose up -d db}. Every test rolls back. */
@SpringBootTest
@Transactional
class EventStoreMigrationTest {

    @Autowired
    JdbcTemplate jdbc;

    private void insert(String stream, int seq) {
        jdbc.update("""
                INSERT INTO events (stream_id, stream_type, seq, type, payload, actor, role, at)
                VALUES (?, 'incident', ?, 'test_event', '{}'::jsonb, 'tester', 'SRE', now())
                """, stream, seq);
    }

    @Test
    void insertsAreAllowedAndSeqIsUniquePerStream() {
        insert("s-1", 1);
        insert("s-1", 2);
        insert("s-2", 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events WHERE stream_id IN ('s-1','s-2')", Integer.class))
                .isEqualTo(3);
        assertThatThrownBy(() -> insert("s-1", 1)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void updateIsRejected() {
        insert("s-u", 1);
        assertThatThrownBy(() -> jdbc.update("UPDATE events SET type = 'x' WHERE stream_id = 's-u'"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void deleteIsRejected() {
        insert("s-d", 1);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM events WHERE stream_id = 's-d'"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    @Test
    void truncateStillWorks() {
        // TRUNCATE is transactional in Postgres, so this is rolled back with the test.
        insert("s-t", 1);
        jdbc.execute("TRUNCATE TABLE events");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events", Integer.class)).isZero();
    }
}
