package com.chabagan.ops.app.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chabagan.ops.app.ingest.directory.Directory;
import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The anti-corruption layer on small synthetic fixtures: no database. */
class FixtureDecoderTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final FixtureDecoder decoder = new FixtureDecoder(mapper);
    private final Directory directory = Directory.of(List.of(
            new ServiceInfo("payments-api", null, "TEAM-PAYMENTS", true, true),
            new ServiceInfo("fx-rates-service", null, "TEAM-PLATFORM", true, true),
            new ServiceInfo("fx-rates-cache", null, "TEAM-PLATFORM", false, true)),
            List.of(new Directory.DirObject("DestinationRule", "ledger-service", "infra/mesh", "destinationrules/ledger-service.yaml")));

    private FixtureDecoder.Decoded decode(String json) throws Exception {
        JsonNode root = mapper.readTree(json);
        return decoder.decode("ds", "ds.json", root, decoder.effectiveDirectory(root, directory));
    }

    private static final String WINDOW = "\"window\":{\"start\":\"2026-12-03T02:00:00+06:00\",\"end\":\"2026-12-03T02:05:00+06:00\"}";

    @Test
    void compactRowsGetDerivedIdsAndOffsetTimestamps() throws Exception {
        var d = decode("{" + WINDOW + ",\"request_observations\":{\"columns\":[\"timestamp\",\"route\",\"service\",\"outcome\","
                + "\"attempt_number\",\"is_canary\",\"mesh_rejected\",\"latency_ms\"],\"rows\":["
                + "[0,\"/a\",\"payments-api\",\"success\",1,false,false,39],"
                + "[0,\"/a\",\"payments-api\",\"success\",1,false,false,39],"
                + "[61,\"/a\",\"payments-api\",\"error\",2,true,true,50]]}}");
        assertThat(d.requests()).hasSize(3); // identical rows are still separate requests
        assertThat(d.requests().get(0).id()).isEqualTo("REQ-00001");
        assertThat(d.requests().get(2).id()).isEqualTo("REQ-00003");
        assertThat(d.requests().get(0).timestamp()).isEqualTo(Instant.parse("2026-12-02T20:00:00Z"));
        assertThat(d.requests().get(2).timestamp()).isEqualTo(Instant.parse("2026-12-02T20:01:01Z"));
        assertThat(d.requests().get(2).canary()).isTrue();
        assertThat(d.requests().get(2).attemptNumber()).isEqualTo(2);
        assertThat(d.context().now()).isEqualTo(Instant.parse("2026-12-02T20:05:00Z")); // window end, no decision time
    }

    @Test
    void decisionTimeBecomesNowWhenTheFixtureStatesOne() throws Exception {
        var d = decode("{" + WINDOW + ",\"context\":{\"decision_time\":\"2026-12-03T02:03:00+06:00\"},\"log_lines\":[]}");
        assertThat(d.context().now()).isEqualTo(Instant.parse("2026-12-02T20:03:00Z"));
    }

    @Test
    void unknownServicesAreKeptVerbatimAndFlaggedNeverMappedToASimilarName() throws Exception {
        var d = decode("{" + WINDOW + ",\"request_observations\":{\"columns\":[\"timestamp\",\"service\",\"outcome\"],"
                + "\"rows\":[[0,\"fx-rates-svc\",\"error\"],[1,\"fx-rates-cache\",\"error\"],[2,\"fx-rates-service\",\"error\"]]}}");
        assertThat(d.requests().get(0).service()).isEqualTo("fx-rates-svc");
        assertThat(d.requests().get(0).flags()).containsExactly("unknown_service:fx-rates-svc");
        assertThat(d.requests().get(1).flags()).isEmpty();
        assertThat(d.requests().get(2).flags()).isEmpty();
        assertThat(d.unknownServices()).containsExactly("fx-rates-svc");
        assertThat(d.flagCounts()).containsEntry("unknown_service", 1);
    }

    @Test
    void fixtureServiceDirectoryOverridesTheConfiguredOne() throws Exception {
        var d = decode("{" + WINDOW + ",\"context\":{\"services\":[{\"id\":\"only-one\",\"owner\":\"T\",\"edge_path\":true}]},"
                + "\"log_lines\":[{\"id\":\"L1\",\"timestamp\":\"2026-12-03T02:00:01+06:00\",\"service\":\"payments-api\","
                + "\"level\":\"WARN\",\"message\":\"m\",\"trace_id\":\"t\"}]}");
        assertThat(d.directorySource()).isEqualTo("fixture");
        assertThat(d.logs().get(0).flags()).containsExactly("unknown_service:payments-api");
        assertThat(d.logs().get(0).level()).isEqualTo("warn");
    }

    @Test
    void sameSeriesSameWindowIsOneObservationButDifferentEntitiesStaySeparate() throws Exception {
        var d = decode("{" + WINDOW + ",\"metric_series\":["
                + "{\"id\":\"M1\",\"name\":\"http_requests_total\",\"labels\":{\"service\":\"fx-rates-service\"},\"window_start\":\"2026-12-03T02:00:00+06:00\",\"window_end\":\"2026-12-03T02:05:00+06:00\",\"value\":100},"
                + "{\"id\":\"M2\",\"name\":\"http_requests_total\",\"labels\":{\"service\":\"fx-rates-service\"},\"window_start\":\"2026-12-03T02:00:00+06:00\",\"window_end\":\"2026-12-03T02:05:00+06:00\",\"value\":100},"
                + "{\"id\":\"M3\",\"name\":\"http_requests_total\",\"labels\":{\"service\":\"fx-rates-cache\"},\"window_start\":\"2026-12-03T02:00:00+06:00\",\"window_end\":\"2026-12-03T02:05:00+06:00\",\"value\":100},"
                + "{\"id\":\"M4\",\"name\":\"http_requests_total\",\"labels\":{\"service\":\"fx-rates-service\"},\"window_start\":\"2026-12-03T02:05:00+06:00\",\"window_end\":\"2026-12-03T02:10:00+06:00\",\"value\":100}]}");
        assertThat(d.samples()).extracting("seriesId").containsExactly("M1", "M3", "M4");
        assertThat(d.duplicatesDropped()).containsEntry("metric_samples", 1);
        assertThat(d.samples().get(0).kind()).isEqualTo(MetricKind.WINDOW_TOTAL);
    }

    @Test
    void duplicateLogsAndSpansAreDroppedByNaturalKey() throws Exception {
        String log = "{\"id\":\"%s\",\"timestamp\":\"2026-12-03T02:00:01+06:00\",\"service\":\"payments-api\",\"level\":\"warn\",\"message\":\"m\",\"trace_id\":\"t1\"}";
        String span = "{\"id\":\"%s\",\"trace_id\":\"t1\",\"span_id\":\"s1\",\"parent_span_id\":null,\"service\":\"payments-api\",\"span_kind\":\"SERVER\",\"status_code\":\"ERROR\",\"attributes\":{}}";
        var d = decode("{" + WINDOW + ",\"log_lines\":[" + log.formatted("L1") + "," + log.formatted("L2") + "],\"trace_spans\":["
                + span.formatted("S1") + "," + span.formatted("S2") + "]}");
        assertThat(d.logs()).extracting("id").containsExactly("L1");
        assertThat(d.spans()).extracting("id").containsExactly("S1");
        assertThat(d.duplicatesDropped()).containsEntry("log_lines", 1).containsEntry("trace_spans", 1);
    }

    @Test
    void sameIdOnTwoDifferentRecordsRejectsTheFile() {
        String log = "{\"id\":\"L1\",\"timestamp\":\"2026-12-03T02:00:0%d+06:00\",\"service\":\"payments-api\",\"level\":\"warn\",\"message\":\"m\",\"trace_id\":\"t1\"}";
        assertThatThrownBy(() -> decode("{" + WINDOW + ",\"log_lines\":[" + log.formatted(1) + "," + log.formatted(2) + "]}"))
                .isInstanceOf(FixtureException.class).hasMessageContaining("L1");
    }

    @Test
    void timestampWithoutOffsetIsFlaggedAndUnparseableRejectsTheFile() throws Exception {
        var d = decode("{" + WINDOW + ",\"log_lines\":[{\"id\":\"L1\",\"timestamp\":\"2026-12-03T02:00:01\",\"service\":\"payments-api\","
                + "\"level\":\"warn\",\"message\":\"m\",\"trace_id\":\"t\"}]}");
        assertThat(d.logs().get(0).flags()).containsExactly("timestamp_ambiguous");
        assertThatThrownBy(() -> decode("{" + WINDOW + ",\"log_lines\":[{\"id\":\"L1\",\"timestamp\":\"soon\",\"service\":\"payments-api\"}]}"))
                .isInstanceOf(FixtureException.class);
    }

    @Test
    void otlpSpansAndLogsAreNormalised() throws Exception {
        var d = decode("{" + WINDOW + ",\"otlp\":{\"traces\":{\"resourceSpans\":[{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"payments-api\"}}]},"
                + "\"scopeSpans\":[{\"spans\":[{\"traceId\":\"abc\",\"spanId\":\"s1\",\"parentSpanId\":\"\",\"name\":\"POST\",\"kind\":2,"
                + "\"startTimeUnixNano\":\"1796240400000000000\",\"endTimeUnixNano\":\"1796240400040000000\",\"status\":{\"code\":2},"
                + "\"attributes\":[{\"key\":\"http.status_code\",\"value\":{\"intValue\":\"503\"}},{\"key\":\"http.route\",\"value\":{\"stringValue\":\"/x\"}}]}]}]}]},"
                + "\"logs\":{\"resourceLogs\":[{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"payments-api\"}}]},"
                + "\"scopeLogs\":[{\"logRecords\":[{\"timeUnixNano\":\"1796240400000000000\",\"severityText\":\"WARN\",\"body\":{\"stringValue\":\"boom\"},"
                + "\"attributes\":[{\"key\":\"Service_Name\",\"value\":{\"stringValue\":\"payments-api\"}}],\"traceId\":\"abc\"}]}]}]}}}");
        var s = d.spans().get(0);
        assertThat(s.attributes()).containsEntry("http.response.status_code", 503L).doesNotContainKey("http.status_code");
        assertThat(s.spanKind()).isEqualTo("SERVER");
        assertThat(s.statusCode()).isEqualTo("ERROR");
        assertThat(s.parentSpanId()).isNull();
        assertThat(s.service()).isEqualTo("payments-api");
        assertThat(s.start()).isEqualTo(Instant.parse("2026-12-02T19:40:00Z"));
        var l = d.logs().get(0);
        assertThat(l.level()).isEqualTo("warn");
        assertThat(l.attributes()).containsEntry("service.name", "payments-api").doesNotContainKey("Service_Name");
        assertThat(l.message()).isEqualTo("boom");
    }

    @Test
    void counterPointsLandOnTheirMinuteAndScrapeGapsStayGaps() throws Exception {
        var d = decode("{\"window\":{\"start\":\"2026-12-03T02:00:00+06:00\",\"end\":\"2026-12-03T02:03:00+06:00\",\"step_seconds\":60,\"points\":3},"
                + "\"counters\":[{\"name\":\"c\",\"labels\":{\"destination_service\":\"payments-api\"},\"values\":[5,null,0],\"type\":\"counter\"},"
                + "{\"name\":\"g\",\"labels\":{},\"values\":[1,2,3],\"type\":\"gauge\"}]}");
        assertThat(d.samples()).hasSize(6);
        var c = d.samples().subList(0, 3);
        assertThat(c).extracting("value").containsExactly(5.0, null, 0.0);
        assertThat(c.get(2).windowStart()).isEqualTo(Instant.parse("2026-12-02T20:02:00Z"));
        assertThat(c.get(0).kind()).isEqualTo(MetricKind.COUNTER);
        assertThat(d.samples().get(3).kind()).isEqualTo(MetricKind.GAUGE);
        assertThat(d.counts()).containsEntry("metric_series", 2).containsEntry("metric_samples", 6);
    }

    @Test
    void revisionsKeepCommitMergeAndSyncTimesAndFlagUnknownObjects() throws Exception {
        var d = decode("{" + WINDOW + ",\"config_revisions\":["
                + "{\"id\":\"R1\",\"repository\":\"infra/mesh\",\"path\":\"destinationrules/ledger-service.yaml\",\"object_kind\":\"DestinationRule\",\"object_name\":\"ledger-service\",\"field\":\"f\",\"previous_value\":\"1\",\"current_value\":\"2\",\"commit_sha\":\"abc\",\"author\":\"a\",\"committed_at\":\"2026-12-03T01:43:00+06:00\",\"merged_at\":\"2026-12-03T01:43:30+06:00\",\"synced_at\":\"2026-12-03T01:44:00+06:00\",\"message\":\"m\",\"is_emergency\":true},"
                + "{\"id\":\"R2\",\"repository\":\"infra/mesh\",\"path\":\"destinationrules/fx-rates-service.yaml\",\"object_kind\":\"DestinationRule\",\"object_name\":\"fx-rates-service\",\"field\":\"f\",\"previous_value\":\"1\",\"current_value\":\"2\",\"commit_sha\":\"abd\",\"author\":\"a\",\"committed_at\":\"2026-12-03T01:43:00+06:00\",\"message\":\"m\",\"is_emergency\":false}]}");
        var r1 = d.revisions().get(0);
        assertThat(r1.committedAt()).isEqualTo(Instant.parse("2026-12-02T19:43:00Z"));
        assertThat(r1.mergedAt()).isEqualTo(Instant.parse("2026-12-02T19:43:30Z"));
        assertThat(r1.syncedAt()).isEqualTo(Instant.parse("2026-12-02T19:44:00Z"));
        assertThat(r1.emergency()).isTrue();
        assertThat(r1.flags()).isEmpty();
        assertThat(d.revisions().get(1).flags()).hasSize(1).first().asString().startsWith("unknown_object:");
        assertThat(d.revisions().get(1).mergedAt()).isNull();
    }

    @Test
    void aFileWithNoTelemetrySectionsIsRejected() {
        assertThatThrownBy(() -> decode("{\"hello\":1}")).isInstanceOf(FixtureException.class)
                .hasMessageContaining("not a telemetry fixture");
    }
}
