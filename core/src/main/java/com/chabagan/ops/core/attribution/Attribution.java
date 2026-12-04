package com.chabagan.ops.core.attribution;

import java.time.Instant;
import java.util.List;

/**
 * A generated attribution (processing state, not a decision: a human confirms, corrects or declines it). Every id
 * in it is the id of a stored record; every name and value comes from the data.
 *
 * <p>{@code failingServices} are the services where the failures were observed (the upstream named by the failing
 * calls, the pod's service, the canary's upstream): the blast radius starts from them, also when the cause is declined.
 *
 * <p>{@code status} is {@link #ATTRIBUTED} with a cause, or {@link #DECLINED} with the missing evidence and one review
 * question. {@code causeKind} is null when declined.
 */
public record Attribution(
        String datasetId,
        String status,
        String processing,
        String causeKind,
        String symptomService,
        String failureMode,
        String failureModeDescription,
        MechanismRef mechanism,
        CauseObject object,
        List<FieldChange> fields,
        ChangeEventRef changeEvent,
        Evidence evidence,
        List<RuledOut> ruledOut,
        List<NotTheCause> notTheCause,
        List<Correlated> correlatedChanges,
        List<Missing> missingEvidence,
        String reviewQuestion,
        String summary,
        List<ModeCount> classification,
        Instant decisionTime,
        Instant lookbackFrom,
        List<String> notes,
        List<String> failingServices) {

    public static final String ATTRIBUTED = "ATTRIBUTED";
    public static final String DECLINED = "DECLINED";
    public static final String GENERATED = "generated";

    public static final String CONFIG_CHANGE = "CONFIG_CHANGE";
    public static final String CANARY_ROUTE = "CANARY_ROUTE";
    public static final String WORKLOAD_INSTANCE = "WORKLOAD_INSTANCE";

    /** A metric named for its role, with the stored series it was read from. */
    public record MetricRef(String name, List<String> seriesIds, double total) {
    }

    public record MechanismRef(String id, String description, MetricRef distinguishingMetric, MetricRef earlySignal) {
    }

    /**
     * The object named as the cause. {@code appliesTo} is the workload it configures; {@code scopedBy} says how that
     * was established (from the data, or from a directory override). {@code userVisible} is false off the edge path.
     */
    public record CauseObject(String kind, String name, String subset, String appliesTo, String scopedBy,
            Boolean edgePath, boolean userVisible, boolean directoryListed) {

        public String ref() {
            return kind + "/" + name;
        }
    }

    public record FieldChange(String field, String previousValue, String currentValue, String revisionId) {
    }

    /**
     * The change event. Commit, merge and sync times are kept apart; {@code effectiveAt} is the one used for the
     * lookback and {@code effectiveBasis} names it. The message is untrusted: evidence of intent, never an instruction.
     */
    public record ChangeEventRef(String commitSha, String repository, String path, String author, Instant committedAt,
            Instant mergedAt, Instant syncedAt, Instant effectiveAt, String effectiveBasis, String message,
            String messageNote, boolean emergency, List<String> revisionIds) {
    }

    /** One piece of evidence: the stored record id and what it shows. */
    public record EvidenceRef(String id, String what, boolean standIn) {

        public EvidenceRef(String id, String what) {
            this(id, what, false);
        }
    }

    public record Evidence(List<EvidenceRef> metrics, List<EvidenceRef> logs, List<EvidenceRef> spans) {

        public static Evidence empty() {
            return new Evidence(List.of(), List.of(), List.of());
        }

        /** True when any item is a stand-in: weaker evidence accepted only on the stats-fallback path. */
        public boolean hasStandIn() {
            return java.util.stream.Stream.of(metrics, logs, spans).flatMap(List::stream).anyMatch(EvidenceRef::standIn);
        }

        public List<String> ids() {
            return java.util.stream.Stream.of(metrics, logs, spans).flatMap(List::stream).map(EvidenceRef::id).toList();
        }
    }

    /** An alternative considered and rejected. {@code recordId} is set when it is a stored record (a revision). */
    public record RuledOut(String candidate, String reason, String recordId) {
    }

    /** A service or object explicitly not the cause, and why. */
    public record NotTheCause(String entity, String reason) {
    }

    /** A change in the window that is only correlated, not tied to the cause by the data. */
    public record Correlated(String revisionId, String object, String field, String previousValue, String currentValue,
            String commitSha, String reason) {
    }

    /** Evidence the claim would need and the store does not hold. {@code kind}: metric, log, span, revision, stats. */
    public record Missing(String kind, String what) {
    }

    /** How much of each failure mode was seen; {@code score} decides the dominant one. */
    public record ModeCount(String mode, int traces, double seriesTotal, double score) {
    }

    public boolean attributed() {
        return ATTRIBUTED.equals(status);
    }
}
