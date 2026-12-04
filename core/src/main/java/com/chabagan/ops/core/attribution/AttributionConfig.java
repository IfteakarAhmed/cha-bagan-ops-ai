package com.chabagan.ops.core.attribution;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The R2 configuration as plain data (config/attribution.yaml). The engine holds no flag, field or metric name of its
 * own: everything it matches on comes from here, and everything it names comes from the stored data.
 */
public record AttributionConfig(
        Duration lookback,
        int queryLimit,
        int requestRowLimit,
        List<FailureModeRule> failureModes,
        List<MessageHint> logMessageHints,
        List<String> failureLogLevels,
        MessageKeys logMessageKeys,
        List<String> spanUpstreamKeys,
        List<String> failureOutcomes,
        List<FlagSeries> flagSeries,
        List<Mechanism> mechanisms,
        List<HealthSignal> upstreamHealth,
        Canary canary,
        Pod pod,
        StatsFallback statsFallback,
        UpstreamDown upstreamDown) {

    /** Without an upstream-down rule: an absent upstream is not treated as a cause of its own. */
    public AttributionConfig(Duration lookback, int queryLimit, int requestRowLimit, List<FailureModeRule> failureModes,
            List<MessageHint> logMessageHints, List<String> failureLogLevels, MessageKeys logMessageKeys,
            List<String> spanUpstreamKeys, List<String> failureOutcomes, List<FlagSeries> flagSeries,
            List<Mechanism> mechanisms, List<HealthSignal> upstreamHealth, Canary canary, Pod pod,
            StatsFallback statsFallback) {
        this(lookback, queryLimit, requestRowLimit, failureModes, logMessageHints, failureLogLevels, logMessageKeys,
                spanUpstreamKeys, failureOutcomes, flagSeries, mechanisms, upstreamHealth, canary, pod, statsFallback,
                null);
    }

    /** Without a stats fallback: a mechanism is chosen only from a collected distinguishing metric. */
    public AttributionConfig(Duration lookback, int queryLimit, int requestRowLimit, List<FailureModeRule> failureModes,
            List<MessageHint> logMessageHints, List<String> failureLogLevels, MessageKeys logMessageKeys,
            List<String> spanUpstreamKeys, List<String> failureOutcomes, List<FlagSeries> flagSeries,
            List<Mechanism> mechanisms, List<HealthSignal> upstreamHealth, Canary canary, Pod pod) {
        this(lookback, queryLimit, requestRowLimit, failureModes, logMessageHints, failureLogLevels, logMessageKeys,
                spanUpstreamKeys, failureOutcomes, flagSeries, mechanisms, upstreamHealth, canary, pod, null, null);
    }

    /** Reporter side a flag rule applies to. */
    public enum Reporter {
        ANY, SOURCE, DESTINATION, BOTH;

        public static Reporter parse(String s) {
            return valueOf(s == null ? "ANY" : s.trim().toUpperCase(java.util.Locale.ROOT));
        }
    }

    /** One row of the classifier table. {@code flag} "-" means no flag. */
    public record FailureModeRule(String flag, Reporter reporter, List<String> status, String mode, String description,
            boolean amplifier) {

        public boolean noFlag() {
            return "-".equals(flag);
        }

        /** True when the code is in one of the listed codes or classes; a null code matches on the flag alone. */
        public boolean statusMatches(Integer code) {
            if (code == null || status == null || status.isEmpty()) {
                return true;
            }
            for (String s : status) {
                String t = s.trim().toLowerCase(java.util.Locale.ROOT);
                if (t.endsWith("xx") && t.length() == 3 && code / 100 == t.charAt(0) - '0') {
                    return true;
                }
                if (t.equals(String.valueOf(code))) {
                    return true;
                }
            }
            return false;
        }
    }

    /** A message text that stands for a flag in logs that carry none. */
    public record MessageHint(String contains, String flag) {
    }

    /** JSON keys read from log messages, by meaning. */
    public record MessageKeys(List<String> status, List<String> upstream, List<String> pod, List<String> reason) {
    }

    /** A series that carries a response flag per label set. */
    public record FlagSeries(String name, String flagLabel, String codeLabel, String reporterLabel, String sourceLabel,
            String destinationLabel) {
    }

    /** Where a mechanism's object lives relative to the failure. */
    public enum Scope {
        UPSTREAM, REPORTER;

        public static Scope parse(String s) {
            return valueOf(s == null ? "UPSTREAM" : s.trim().toUpperCase(java.util.Locale.ROOT));
        }
    }

    /** One mechanism of the catalog. {@code earlySignal} may be null. */
    public record Mechanism(String id, String failureMode, String description, Scope scope, List<String> objectKinds,
            List<String> fields, String distinguishingMetric, String earlySignal) {

        public boolean fieldMatches(String field) {
            return field != null && fields.stream().anyMatch(g -> Globs.matches(g, field));
        }

        public boolean kindMatches(String kind) {
            return objectKinds == null || objectKinds.isEmpty() || objectKinds.contains(kind);
        }
    }

    /** A series whose label equals the upstream's name and whose value shows it is serving. */
    public record HealthSignal(String metric, String label) {
    }

    public record Canary(double minShare, int minFailures, String contextKey, Map<String, String> markers,
            List<String> metrics, List<String> fields) {
    }

    /** A pod is unhealthy when {@code metric{label=pod}} compares to {@code value} by {@code when} (eq, gt, lt). */
    public record PodCondition(String metric, String label, String when, double value) {

        public boolean holds(double v) {
            return switch (when) {
                case "eq" -> v == value;
                case "gt" -> v > value;
                case "lt" -> v < value;
                default -> throw new IllegalArgumentException("pod condition 'when' must be eq, gt or lt: " + when);
            };
        }
    }

    /** A counter of the user-visible failures: {@code name{label=<symptom service>}} supports the symptom, not a mechanism. */
    public record SymptomSeries(String name, String label) {
    }

    /**
     * What may stand in when the mesh stats that tell the mechanisms of one failure mode apart are not collected.
     * {@code objectKeys} are JSON log-message keys whose value names a control-plane object ("Kind/name");
     * {@code symptomSeries} are failure counters labelled with the symptom service.
     */
    public record StatsFallback(List<String> objectKeys, List<SymptomSeries> symptomSeries) {
        public StatsFallback {
            objectKeys = objectKeys == null ? List.of() : List.copyOf(objectKeys);
            symptomSeries = symptomSeries == null ? List.of() : List.copyOf(symptomSeries);
        }
    }

    /**
     * An upstream that no longer serves at all (every health signal at or below zero) explains the failure modes
     * listed in {@code failureModes}: hosts are "ejected" or "unready" because none is left, so the mesh limits that
     * usually explain such a mode are consequences. The cause is then a change, within the lookback, on an object tied
     * to that upstream and implicated by the upstream's own failure log (the log names the changed field's leaf key).
     * {@code mechanismId} and {@code description} name the mechanism the way a catalog entry would.
     */
    public record UpstreamDown(List<String> failureModes, String mechanismId, String description,
            List<String> objectKinds) {
        public UpstreamDown {
            failureModes = failureModes == null ? List.of() : List.copyOf(failureModes);
            objectKinds = objectKinds == null ? List.of() : List.copyOf(objectKinds);
            if (mechanismId == null || mechanismId.isBlank()) {
                throw new IllegalArgumentException("upstream_down.mechanism is required");
            }
        }

        public boolean kindMatches(String kind) {
            return objectKinds.isEmpty() || objectKinds.contains(kind);
        }
    }

    public record Deployment(String label, String ready, String desired) {
    }

    public record Pod(List<String> attributeKeys, List<PodCondition> unhealthy, Deployment deployment) {
    }

    public AttributionConfig {
        failureModes = List.copyOf(failureModes);
        logMessageHints = List.copyOf(logMessageHints);
        failureLogLevels = List.copyOf(failureLogLevels);
        spanUpstreamKeys = List.copyOf(spanUpstreamKeys);
        failureOutcomes = List.copyOf(failureOutcomes);
        flagSeries = List.copyOf(flagSeries);
        mechanisms = List.copyOf(mechanisms);
        upstreamHealth = List.copyOf(upstreamHealth);
        if (lookback == null || lookback.isNegative() || lookback.isZero()) {
            throw new IllegalArgumentException("lookback must be a positive duration");
        }
        if (queryLimit <= 0 || requestRowLimit <= 0) {
            throw new IllegalArgumentException("query_limit and request_row_limit must be positive");
        }
    }

    /** The rule describing a mode, for its description and amplifier flag. */
    public java.util.Optional<FailureModeRule> rule(String mode) {
        return failureModes.stream().filter(r -> r.mode().equals(mode)).findFirst();
    }
}
