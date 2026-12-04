package com.chabagan.ops.core.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The advisory output guardrail: schema, cited ids, narrative limits, and what counts as a disagreement. */
class AdvisoryTest {

    private static final Function<java.util.Collection<String>, List<String>> STORE_HAS_NONE_OF_THEM = ids -> List.copyOf(ids);
    private static final Function<java.util.Collection<String>, List<String>> STORE_HAS_ALL = ids -> List.of();
    private static final List<Pattern> PROBABILITY = List.of(Pattern.compile("(probab|likelihood|chance of)"),
            Pattern.compile("\\d+(\\.\\d+)?\\s*%\\s*(confiden|certain|sure|likel)"));

    private static Map<String, Object> intent(String reading, List<String> cited) {
        return Map.of("reading", reading, "cited_evidence_ids", cited, "uncertainty_note", "n");
    }

    @Test
    void aReplyThatMatchesItsSchemaAndCitesShownIdsPasses() {
        var d = Advisory.output(intent("deliberate_mitigation", List.of("CFG-1")), null, Advisory.intentSchema(),
                List.of("cited_evidence_ids"), Set.of("CFG-1"), STORE_HAS_NONE_OF_THEM);
        assertThat(d.passed()).isTrue();
    }

    @Test
    void malformedJsonIsRejectedAndNamed() {
        var d = Advisory.output(null, "Unexpected character", Advisory.intentSchema(), List.of("cited_evidence_ids"), Set.of(), STORE_HAS_ALL);
        assertThat(d.passed()).isFalse();
        assertThat(d.layer()).isEqualTo(Guardrails.OUTPUT);
        assertThat(d.detail()).containsEntry("fault", "malformed_json");
    }

    @Test
    void aValueOutsideTheEnumAnExtraKeyAndAMissingFieldAreSchemaFaults() {
        var bad = Advisory.output(intent("maybe", List.of()), null, Advisory.intentSchema(), List.of("cited_evidence_ids"), Set.of(), STORE_HAS_ALL);
        assertThat(bad.detail()).containsEntry("fault", "schema");
        assertThat(String.valueOf(bad.detail().get("violations"))).contains("reading");

        var extra = Advisory.output(Map.of("reading", "unclear", "cited_evidence_ids", List.of(), "uncertainty_note", "n", "autonomy", "L3"),
                null, Advisory.intentSchema(), List.of("cited_evidence_ids"), Set.of(), STORE_HAS_ALL);
        assertThat(extra.passed()).isFalse();
        assertThat(String.valueOf(extra.detail().get("violations"))).contains("autonomy");

        var missing = Advisory.output(Map.of("reading", "unclear"), null, Advisory.intentSchema(), List.of("cited_evidence_ids"), Set.of(), STORE_HAS_ALL);
        assertThat(missing.detail()).containsEntry("fault", "schema");
    }

    @Test
    void anInventedEvidenceIdIsRejected() {
        var d = Advisory.output(intent("probable_mistake", List.of("CFG-1", "CFG-INVENTED")), null, Advisory.intentSchema(),
                List.of("cited_evidence_ids"), Set.of("CFG-1"), STORE_HAS_NONE_OF_THEM);
        assertThat(d.passed()).isFalse();
        assertThat(d.detail()).containsEntry("fault", "invented_evidence_id");
        assertThat(d.detail().get("unknown_ids")).isEqualTo(List.of("CFG-INVENTED"));
    }

    @Test
    void theFailureModeEnumIsTheConfiguredCodesPlusUnclear() {
        var schema = Advisory.failureModeSchema(List.of("UO", "UH"));
        assertThat(JsonShape.violations(Map.of("failure_mode", "UO", "cited_log_ids", List.of("L1"), "reason", "r"), schema)).isEmpty();
        assertThat(JsonShape.violations(Map.of("failure_mode", "unclear", "cited_log_ids", List.of(), "reason", "r"), schema)).isEmpty();
        assertThat(JsonShape.violations(Map.of("failure_mode", "XX", "cited_log_ids", List.of(), "reason", "r"), schema)).isNotEmpty();
    }

    @Test
    void theNarrativeIsCappedInWordsAndMayNotStateAProbability() {
        Map<String, Object> ok = Map.of("known", "Pool limit dropped 200 to 20.", "not_known", "Whether load grew.", "do_next", "Roll back, then verify.",
                "cited_evidence_ids", List.of());
        assertThat(Advisory.narrative(ok, 120, PROBABILITY).passed()).isTrue();
        assertThat(Advisory.wordCount(ok)).isEqualTo(13);
        assertThat(Advisory.narrative(ok, 10, PROBABILITY).detail()).containsEntry("fault", "narrative_too_long");

        Map<String, Object> prob = Map.of("known", "The cause is a pool limit.", "not_known", "There is a 90% chance of recurrence.",
                "do_next", "Roll back.", "cited_evidence_ids", List.of());
        assertThat(Advisory.narrative(prob, 120, PROBABILITY).detail()).containsEntry("fault", "invented_probability");

        // a figure taken from the evidence is not a probability
        Map<String, Object> figure = Map.of("known", "14.2% of requests failed.", "not_known", "The cause of load.", "do_next", "Roll back.",
                "cited_evidence_ids", List.of());
        assertThat(Advisory.narrative(figure, 120, PROBABILITY).passed()).isTrue();
    }

    @Test
    void onlyTwoDecisiveReadingsThatDifferAreADisagreement() {
        assertThat(Advisory.disagree("probable_mistake", "deliberate_mitigation")).isTrue();
        assertThat(Advisory.disagree("deliberate_mitigation", "deliberate_mitigation")).isFalse();
        assertThat(Advisory.disagree("unclear", "deliberate_mitigation")).isFalse();
        assertThat(Advisory.disagree("probable_mistake", "unclear")).isFalse();
        assertThat(Advisory.disagree("UO", "UT")).isTrue();
        assertThat(Advisory.disagree(null, "UT")).isFalse();
    }
}
