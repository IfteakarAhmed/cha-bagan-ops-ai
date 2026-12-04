package com.chabagan.ops.core.agent;

import com.chabagan.ops.core.agent.Guardrails.Decision;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The three advisory language-model tasks (intent assessment, failure-mode reading, operator narrative): their output
 * schemas, the output guardrail that checks them, and the comparison with the rule-based reading. Pure code, outside
 * the model. A model's answer here is ADVISORY: it is stored beside the rules' answer and can only make a person look
 * (when the two disagree); it never changes a decision, an autonomy level or a state by itself.
 */
public final class Advisory {

    private Advisory() {
    }

    public static final String INTENT = "intent_assessment";
    public static final String FAILURE_MODE = "failure_mode_reading";
    public static final String NARRATIVE = "operator_narrative";

    public static final String DELIBERATE = "deliberate_mitigation";
    public static final String MISTAKE = "probable_mistake";
    public static final String UNCLEAR = "unclear";

    /** The decisive readings: when the model and the rules both hold one of these and they differ, a person reviews. */
    public static final List<String> INTENT_READINGS = List.of(DELIBERATE, MISTAKE, UNCLEAR);

    /** JSON schema of the intent reply: {@code {reading, cited_evidence_ids[], uncertainty_note}}. */
    public static Map<String, Object> intentSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("reading", Map.of("type", "string", "enum", INTENT_READINGS));
        props.put("cited_evidence_ids", Map.of("type", "array", "maxItems", 12, "items", Map.of("type", "string", "minLength", 1)));
        props.put("uncertainty_note", Map.of("type", "string", "minLength", 1, "maxLength", 400));
        return object(props, List.of("reading", "cited_evidence_ids", "uncertainty_note"));
    }

    /** JSON schema of the log reading: {@code {failure_mode, cited_log_ids[], reason}}; {@code modes} are the codes (UO, UC...). */
    public static Map<String, Object> failureModeSchema(Collection<String> modes) {
        List<String> allowed = new ArrayList<>(modes);
        allowed.add(UNCLEAR);
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("failure_mode", Map.of("type", "string", "enum", allowed));
        props.put("cited_log_ids", Map.of("type", "array", "maxItems", 20, "items", Map.of("type", "string", "minLength", 1)));
        props.put("reason", Map.of("type", "string", "minLength", 1, "maxLength", 400));
        return object(props, List.of("failure_mode", "cited_log_ids", "reason"));
    }

    /** JSON schema of the narrative: what is known, what is not known, what to do; together at most {@code maxWords} words. */
    public static Map<String, Object> narrativeSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("known", Map.of("type", "string", "minLength", 1, "maxLength", 900));
        props.put("not_known", Map.of("type", "string", "minLength", 1, "maxLength", 900));
        props.put("do_next", Map.of("type", "string", "minLength", 1, "maxLength", 900));
        props.put("cited_evidence_ids", Map.of("type", "array", "maxItems", 12, "items", Map.of("type", "string", "minLength", 1)));
        return object(props, List.of("known", "not_known", "do_next", "cited_evidence_ids"));
    }

    private static Map<String, Object> object(Map<String, Object> props, List<String> required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", props);
        s.put("required", required);
        s.put("additionalProperties", false);
        return s;
    }

    /**
     * Output guardrail for an advisory reply: it must parse ({@code parseError} non-null if it did not), conform to
     * {@code schema}, and every id under {@code citeKeys} must exist in the store ({@code unresolved} returns the ids that do
     * not) and be one the model was actually shown ({@code shown}). The faults are named: malformed_json, schema,
     * invented_evidence_id.
     */
    public static Decision output(Map<String, Object> parsed, String parseError, Map<String, Object> schema, List<String> citeKeys,
            Set<String> shown, Function<Collection<String>, List<String>> unresolved) {
        if (parsed == null) {
            return Decision.reject(Guardrails.OUTPUT, "The reply is not valid JSON: " + parseError, Map.of("fault", "malformed_json"));
        }
        List<String> violations = JsonShape.violations(parsed, schema);
        if (!violations.isEmpty()) {
            return Decision.reject(Guardrails.OUTPUT, "The reply does not match its JSON schema: " + violations,
                    Map.of("fault", "schema", "violations", violations));
        }
        List<String> cited = new ArrayList<>();
        for (String k : citeKeys) {
            if (parsed.get(k) instanceof List<?> l) {
                l.forEach(x -> cited.add(String.valueOf(x)));
            }
        }
        List<String> notShown = cited.stream().filter(i -> !shown.contains(i)).toList();
        List<String> unknown = new ArrayList<>(unresolved.apply(notShown));
        if (!unknown.isEmpty()) {
            return Decision.reject(Guardrails.OUTPUT, "The reply cites evidence that does not exist in the store: " + unknown,
                    Map.of("fault", "invented_evidence_id", "unknown_ids", unknown));
        }
        return Decision.pass(Guardrails.OUTPUT, "The reply parses, matches its schema and cites only stored evidence.");
    }

    /**
     * The narrative's two extra output rules: at most {@code maxWords} words across the three parts, and no probability
     * stated (a pattern from configuration). Numbers taken from the evidence ("14.2% of requests failed") are fine;
     * "70% likely" and "high confidence" are not: the platform has no calibrated probability to quote.
     */
    public static Decision narrative(Map<String, Object> parsed, int maxWords, List<Pattern> probabilityPatterns) {
        int words = wordCount(parsed);
        if (maxWords > 0 && words > maxWords) {
            return Decision.reject(Guardrails.OUTPUT, "The narrative has " + words + " words; the limit is " + maxWords + ".",
                    Map.of("fault", "narrative_too_long", "words", words, "max_words", maxWords));
        }
        for (String k : List.of("known", "not_known", "do_next")) {
            String t = String.valueOf(parsed.get(k)).toLowerCase(Locale.ROOT);
            for (Pattern p : probabilityPatterns) {
                if (p.matcher(t).find()) {
                    return Decision.reject(Guardrails.OUTPUT, "The narrative states a probability or confidence ('" + p.pattern()
                            + "' in " + k + "). The platform has no calibrated probability to quote.",
                            Map.of("fault", "invented_probability", "field", k, "pattern", p.pattern()));
                }
            }
        }
        return Decision.pass(Guardrails.OUTPUT, "The narrative is within " + maxWords + " words and states no probability.");
    }

    public static int wordCount(Map<String, Object> narrative) {
        int n = 0;
        for (String k : List.of("known", "not_known", "do_next")) {
            String t = String.valueOf(narrative.getOrDefault(k, "")).strip();
            if (!t.isEmpty()) {
                n += t.split("\\s+").length;
            }
        }
        return n;
    }

    /**
     * Do the model and the rules disagree? Only when both hold a decisive reading and the readings differ. "unclear" on
     * either side is not a disagreement: it says "not sure", it does not contradict.
     */
    public static boolean disagree(String model, String rules) {
        return model != null && rules != null && !UNCLEAR.equals(model) && !UNCLEAR.equals(rules) && !model.equals(rules);
    }
}
