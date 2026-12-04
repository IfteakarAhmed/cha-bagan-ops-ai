package com.chabagan.ops.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import com.chabagan.ops.app.health.HealthController;

/** No database needed: /readyz must report 503 with the standard error body when the DB is down. */
class ReadyzFailureTest {

    @Test
    void readyzIs503WithErrorBodyWhenDatabaseIsDown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), org.mockito.ArgumentMatchers.<Class<Integer>>any()))
                .thenThrow(new DataAccessResourceFailureException("connection refused"));

        ResponseEntity<Map<String, Object>> res = new HealthController(jdbc, new MockEnvironment()).readyz();

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(res.getBody()).containsKeys("error", "message", "detail");
        assertThat(res.getBody().get("error")).isEqualTo("not_ready");
    }
}
