package com.chabagan.ops.app.ingest.acl;

import static org.assertj.core.api.Assertions.assertThat;

import com.chabagan.ops.app.ingest.DatasetId;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AclUnitTest {

    @Test
    void offsetAwareTimestampsBecomeUtc() {
        var p = Timestamps.parse("2026-12-03T02:01:00+06:00");
        assertThat(p.instant()).isEqualTo(Instant.parse("2026-12-02T20:01:00Z"));
        assertThat(p.ambiguous()).isFalse();
        assertThat(Timestamps.parse("2026-12-02T20:01:00Z").instant()).isEqualTo(p.instant());
        assertThat(Timestamps.parse("2026-12-02T15:01:00-05:00").instant()).isEqualTo(p.instant());
    }

    @Test
    void timestampWithoutOffsetIsFlaggedAmbiguousNotTrusted() {
        var p = Timestamps.parse("2026-12-03T02:01:00");
        assertThat(p.ambiguous()).isTrue();
        assertThat(Timestamps.parse("yesterday")).isNull();
        assertThat(Timestamps.parse(null)).isNull();
    }

    @Test
    void unixNanosBecomeInstants() {
        assertThat(Timestamps.fromUnixNano("1796240400000000000")).isEqualTo(Instant.parse("2026-12-02T19:40:00Z"));
        assertThat(Timestamps.fromUnixNano("1796240400000999936").getNano()).isEqualTo(999_936);
        assertThat(Timestamps.fromUnixNano("x")).isNull();
    }

    @Test
    void legacyAttributeNamesBecomeStableOnes() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("http.status_code", 503L);
        raw.put("Service_Name", "payments-api");
        raw.put("http.route", "/v1/payments/charge");
        Map<String, Object> out = AttributeAliases.normalise(raw);
        assertThat(out).containsEntry("http.response.status_code", 503L).containsEntry("service.name", "payments-api")
                .containsEntry("http.route", "/v1/payments/charge").doesNotContainKey("http.status_code");
    }

    @Test
    void stableAttributeWinsWhenBothSpellingsArePresent() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("http.response.status_code", 200L);
        raw.put("http.status_code", 503L);
        assertThat(AttributeAliases.normalise(raw)).containsOnlyKeys("http.response.status_code")
                .containsEntry("http.response.status_code", 200L);
    }

    @Test
    void dedupKeepsFirstAndUsesTheKeyNotTheValue() {
        record Obs(String entity, int value) {
        }
        var items = List.of(new Obs("fx-rates-service", 7), new Obs("fx-rates-cache", 7), new Obs("fx-rates-service", 9));
        var r = Dedup.unique(items, Obs::entity);
        assertThat(r.kept()).extracting(Obs::value).containsExactly(7, 7); // same value, different entity: both stay
        assertThat(r.dropped()).isEqualTo(1);
    }

    @Test
    void datasetIdIsASlugOfTheRelativePath() {
        assertThat(DatasetId.fromPath("corrected/scenario-A.compact.json")).isEqualTo("corrected-scenario-A");
        assertThat(DatasetId.fromPath("scenario-A.compact.json")).isEqualTo("scenario-A");
        assertThat(DatasetId.fromPath("advanced/variants/http2.json")).isEqualTo("advanced-variants-http2");
        assertThat(DatasetId.fromPath("advanced/scenario-I.json")).isEqualTo("advanced-scenario-I");
    }
}
