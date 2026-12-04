package com.chabagan.ops.app.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.chabagan.ops.core.observe.Clock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Replay semantics on synthetic fixtures in a temporary fixtures folder with a temporary directory file:
 * no-op vs replace, dataset id conflicts, rejection, the fixture clock and directory reload without restart.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ReplayChangeTest {

    private static final String SERVICES = """
            services:
              - { id: payments-api, owner: TEAM-PAYMENTS, edge_path: true }
            objects: []
            """;

    static final Path FIXTURES;
    static final Path DIRECTORY;

    static {
        try {
            FIXTURES = Files.createTempDirectory("fixtures-test");
            DIRECTORY = Files.createTempFile("directory-test", ".yaml");
            Files.writeString(DIRECTORY, SERVICES); // the directory must be valid when the context starts
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("ops.fixtures.dir", FIXTURES::toString);
        r.add("ops.directory.path", DIRECTORY::toString);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    Clock clock;

    @BeforeEach
    void reset() throws IOException {
        jdbc.update("DELETE FROM datasets");
        writeDirectory(SERVICES);
    }

    private static void writeDirectory(String yaml) throws IOException {
        Files.writeString(DIRECTORY, yaml);
        // make sure a rewrite within the same millisecond is still seen as a change
        Files.setLastModifiedTime(DIRECTORY, FileTime.fromMillis(System.currentTimeMillis() + (yaml.hashCode() & 0xffff)));
    }

    private static void fixture(String rel, String json) throws IOException {
        Path p = FIXTURES.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, json);
    }

    private ResultActions replay(String file) throws Exception {
        return mvc.perform(post("/scenarios/replay").param("file", file));
    }

    private static String minimal(String title, String extra) {
        return "{\"scenario\":\"Z\",\"title\":\"" + title + "\","
                + "\"window\":{\"start\":\"2026-12-03T02:00:00+06:00\",\"end\":\"2026-12-03T02:05:00+06:00\"},"
                + extra + "\"log_lines\":[{\"id\":\"L1\",\"timestamp\":\"2026-12-03T02:00:01+06:00\",\"service\":\"ledger-service\","
                + "\"level\":\"warn\",\"message\":\"m\",\"trace_id\":\"t\"}]}";
    }

    @Test
    void changedContentReplacesTheDatasetInOneStep() throws Exception {
        fixture("a.json", minimal("first", ""));
        replay("a.json").andExpect(jsonPath("$.status").value("loaded")).andExpect(jsonPath("$.dataset_id").value("a"));
        replay("a.json").andExpect(jsonPath("$.status").value("unchanged"));
        fixture("a.json", minimal("second", ""));
        replay("a.json").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("replaced"))
                .andExpect(jsonPath("$.reason").value("content_changed")).andExpect(jsonPath("$.title").value("second"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_lines", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM datasets", Integer.class)).isEqualTo(1);
    }

    @Test
    void editingTheDirectoryApplyingWithoutRestartFlagsServicesOnTheNextReplay() throws Exception {
        fixture("d.json", minimal("d", ""));
        replay("d.json").andExpect(jsonPath("$.unknown_services[0]").value("ledger-service"));
        replay("d.json").andExpect(jsonPath("$.status").value("unchanged"));

        writeDirectory(SERVICES.replace("services:\n", "services:\n  - { id: ledger-service, owner: TEAM-LEDGER, edge_path: true }\n"));
        replay("d.json").andExpect(jsonPath("$.status").value("replaced")).andExpect(jsonPath("$.reason").value("directory_changed"))
                .andExpect(jsonPath("$.unknown_services.length()").value(0));
        mvc.perform(get("/services")).andExpect(jsonPath("$.services[?(@.id=='ledger-service')].known").value(true));
    }

    @Test
    void twoFilesWithTheSameSlugAreAConflictNotAMerge() throws Exception {
        fixture("x/y-z.json", minimal("one", ""));
        fixture("x-y/z.json", minimal("two", ""));
        replay("x/y-z.json").andExpect(jsonPath("$.dataset_id").value("x-y-z"));
        replay("x-y/z.json").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.detail.kind").value("dataset_id_conflict"));
        assertThat(jdbc.queryForObject("SELECT path FROM datasets WHERE dataset_id = 'x-y-z'", String.class)).isEqualTo("x/y-z.json");
    }

    @Test
    void aRejectedFileStoresNothingAndKeepsTheOldDataset() throws Exception {
        fixture("r.json", minimal("good", ""));
        replay("r.json").andExpect(status().isOk());
        fixture("r.json", minimal("bad", "\"metric_series\":[{\"id\":\"M\",\"name\":\"n\",\"window_start\":\"nonsense\",\"window_end\":\"x\"}],"));
        replay("r.json").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("invalid_fixture"));
        fixture("broken.json", "{ not json");
        replay("broken.json").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.error").value("INVALID_INPUT")).andExpect(jsonPath("$.detail.kind").value("invalid_fixture"));
        assertThat(jdbc.queryForObject("SELECT title FROM datasets WHERE dataset_id = 'r'", String.class)).isEqualTo("good");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM datasets", Integer.class)).isEqualTo(1);
    }

    @Test
    void clockIsDecisionTimeElseWindowEndOfTheLastReplayedFixture() throws Exception {
        fixture("c1.json", minimal("window end only", ""));
        fixture("c2.json", minimal("with decision", "\"context\":{\"decision_time\":\"2026-12-03T02:03:00+06:00\"},"));
        replay("c1.json").andExpect(jsonPath("$.now").value("2026-12-02T20:05:00Z"));
        assertThat(clock.now()).isEqualTo(Instant.parse("2026-12-02T20:05:00Z"));
        replay("c2.json").andExpect(jsonPath("$.now").value("2026-12-02T20:03:00Z"));
        assertThat(clock.now()).isEqualTo(Instant.parse("2026-12-02T20:03:00Z"));
        replay("c1.json"); // an unchanged replay still makes it the active scenario
        assertThat(clock.now()).isEqualTo(Instant.parse("2026-12-02T20:05:00Z"));
    }

    @Test
    void ambiguousTimestampsAndUnknownServicesStayVisibleInTheStoredRecords() throws Exception {
        fixture("f.json", "{\"window\":{\"start\":\"2026-12-03T02:00:00+06:00\",\"end\":\"2026-12-03T02:05:00+06:00\"},"
                + "\"log_lines\":[{\"id\":\"L1\",\"timestamp\":\"2026-12-03T02:00:01\",\"service\":\"payments-apx\",\"level\":\"warn\",\"message\":\"m\",\"trace_id\":\"t\"}]}");
        replay("f.json").andExpect(jsonPath("$.flags.timestamp_ambiguous").value(1))
                .andExpect(jsonPath("$.flags.unknown_service").value(1));
        mvc.perform(get("/observations").param("scenario", "f").param("kind", "log"))
                .andExpect(jsonPath("$.items[0].service").value("payments-apx"))
                .andExpect(jsonPath("$.items[0].flags.length()").value(2));
    }
}
