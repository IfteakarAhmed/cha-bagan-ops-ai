package com.chabagan.ops.app.incident;

import static com.chabagan.ops.app.incident.LifecycleSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.attribution.AttributionTestSupport;
import com.chabagan.ops.app.ingest.FixtureFiles;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** POST /admin/dataset: valid folder switches and resets; bad input is a 400 that changes nothing; other roles are refused. */
@SpringBootTest
@AutoConfigureMockMvc
class DatasetSwitchTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    FixtureFiles files;

    Path original;
    Path temp;

    @BeforeEach
    void setUp() throws IOException {
        AttributionTestSupport.clean(jdbc);
        original = files.root();
        temp = Files.createTempDirectory("dataset-switch").toRealPath();
        copy(original, temp);
    }

    @AfterEach
    void tearDown() throws IOException {
        files.activate(original);
        AttributionTestSupport.clean(jdbc);
        try (Stream<Path> w = Files.walk(temp)) {
            w.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    @Test
    void validFolderSwitchesAndResets() throws Exception {
        JsonNode out = ok(post(mvc, "/admin/dataset", Map.of("path", temp.toString()), PLATFORM));
        assertThat(out.get("active_dataset").asText()).isEqualTo(temp.toString());
        assertThat(out.get("scenarios")).isNotEmpty();
        assertThat(getJson(mvc, "/scenarios").get("fixtures_dir").asText()).isEqualTo(temp.toString());
        assertThat(getJson(mvc, "/scenarios").get("active_dataset").asText()).isEqualTo(temp.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM events", Long.class)).isZero();
    }

    @Test
    void invalidPathIs400AndDatasetUnchanged() throws Exception {
        JsonNode e = error(post(mvc, "/admin/dataset", Map.of("path", temp.resolve("nope").toString()), PLATFORM), 400, "INVALID_INPUT");
        assertThat(e.get("message").asText()).contains("does not exist");
        assertThat(files.root()).isEqualTo(original);
        error(post(mvc, "/admin/dataset", Map.of("path", "relative/dir"), PLATFORM), 400, "INVALID_INPUT");
        error(post(mvc, "/admin/dataset", Map.of("other", "x"), PLATFORM), 400, "INVALID_INPUT");
        assertThat(files.root()).isEqualTo(original);
    }

    @Test
    void missingIndexIs400() throws Exception {
        Files.delete(temp.resolve("index.json"));
        JsonNode e = error(post(mvc, "/admin/dataset", Map.of("path", temp.toString()), PLATFORM), 400, "INVALID_INPUT");
        assertThat(e.get("message").asText()).contains("index.json");
        assertThat(files.root()).isEqualTo(original);
    }

    @Test
    void wrongRoleIs403() throws Exception {
        error(post(mvc, "/admin/dataset", Map.of("path", temp.toString()), SRE), 403, "FORBIDDEN_ROLE");
        assertThat(files.root()).isEqualTo(original);
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> w = Files.walk(from)) {
            for (Path p : (Iterable<Path>) w::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t);
                }
            }
        }
    }
}
