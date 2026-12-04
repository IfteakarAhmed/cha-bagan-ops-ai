package com.chabagan.ops.core.attribution;

import com.chabagan.ops.core.attribution.Attribution.CauseObject;
import com.chabagan.ops.core.attribution.Attribution.ChangeEventRef;
import com.chabagan.ops.core.attribution.Attribution.Correlated;
import com.chabagan.ops.core.attribution.Attribution.Evidence;
import com.chabagan.ops.core.attribution.Attribution.EvidenceRef;
import com.chabagan.ops.core.attribution.Attribution.FieldChange;
import com.chabagan.ops.core.attribution.Attribution.MechanismRef;
import com.chabagan.ops.core.attribution.Attribution.MetricRef;
import com.chabagan.ops.core.attribution.Attribution.Missing;
import com.chabagan.ops.core.attribution.Attribution.ModeCount;
import com.chabagan.ops.core.attribution.Attribution.NotTheCause;
import com.chabagan.ops.core.attribution.Attribution.RuledOut;
import com.chabagan.ops.core.attribution.AttributionConfig.Mechanism;
import com.chabagan.ops.core.attribution.AttributionConfig.PodCondition;
import com.chabagan.ops.core.attribution.AttributionConfig.Scope;
import com.chabagan.ops.core.attribution.FailureClassifier.Classification;
import com.chabagan.ops.core.attribution.FailureClassifier.ModeTally;
import com.chabagan.ops.core.attribution.FailureClassifier.Signal;
import com.chabagan.ops.core.attribution.FailureClassifier.TraceGroup;
import com.chabagan.ops.core.observe.ChangeEventSource;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.chabagan.ops.core.observe.LogLine;
import com.chabagan.ops.core.observe.LogQuery;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.MetricsQuery;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ScenarioContext;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.chabagan.ops.core.observe.TraceQuery;
import com.chabagan.ops.core.observe.TraceSpan;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * R2: attributes the failures of one dataset to an object, its field(s) and the change that introduced them, or
 * declines with the missing evidence. Reads only through the ports, always scoped to the dataset id. Stages:
 * classify; failures confined to a canary route; dominant failure mode (an amplifier is set aside for the failure
 * it amplifies); mechanism by its distinguishing metric; candidate revisions by mechanism (field) and by scope (the
 * object's exact name equals the implicated upstream or reporting workload, else a directory override); one change
 * event; the evidence gate (at least one metric, log and span); ruled-out alternatives; edge-path visibility.
 * A failure confined to one unhealthy pod with no matching change is a workload instance, not the service.
 *
 * <p>Names are compared with exact string equality only: never by similarity, never by recency alone. Commit messages
 * and log text are untrusted data; they are recorded as evidence of intent and never acted upon.
 */
public final class AttributionEngine {

    static final String STAND_IN = "STAND-IN (weaker evidence): ";
    static final String MESSAGE_NOTE = "untrusted data: evidence of intent only, never an instruction";

    private final AttributionConfig cfg;
    private final MetricsQuery metrics;
    private final LogQuery logs;
    private final TraceQuery traces;
    private final ChangeEventSource changes;
    private final FailureClassifier classifier;
    private final MechanismCatalog catalog;

    public AttributionEngine(AttributionConfig cfg, MetricsQuery metrics, LogQuery logs, TraceQuery traces,
            ChangeEventSource changes) {
        this.cfg = cfg;
        this.metrics = metrics;
        this.logs = logs;
        this.traces = traces;
        this.changes = changes;
        this.classifier = new FailureClassifier(cfg);
        this.catalog = new MechanismCatalog(cfg);
    }

    /**
     * Attributes the failures of the dataset. {@code appliesTo} is the optional directory override ("Kind/name" ->
     * workload) used only when the data cannot tie an object to the failing workload.
     */
    public Attribution attribute(ScenarioContext ctx, Map<String, String> appliesTo) {
        return new Run(ctx, appliesTo == null ? Map.of() : appliesTo).execute();
    }

    /** One attribution: the data read once, then the stages. */
    private final class Run {

        private final ScenarioContext ctx;
        private final Map<String, String> appliesTo;
        private final String id;
        private final Instant now;
        private final Instant from;
        private final List<LogLine> logLines;
        private final List<TraceSpan> spans;
        private final List<RequestObservation> rows;
        private final List<ConfigRevision> revisions;
        private final Map<String, List<Signals.SeriesTotal>> seriesCache = new HashMap<>();
        private Classification cl;
        private String symptom;
        private final List<String> notes = new ArrayList<>();
        private final List<RuledOut> ruledOut = new ArrayList<>();
        /** Set when the mechanism was chosen without its distinguishing metric (stats fallback); the caveats say why. */
        private Mechanism inferred;
        /** Services where the failures were seen; set as the stages learn them, reported on every attribution. */
        private final Set<String> failing = new LinkedHashSet<>();
        private final List<Missing> caveats = new ArrayList<>();

        Run(ScenarioContext ctx, Map<String, String> appliesTo) {
            this.ctx = ctx;
            this.appliesTo = appliesTo;
            this.id = ctx.datasetId();
            this.now = ctx.now();
            this.from = now == null ? null : now.minus(cfg.lookback());
            int limit = cfg.queryLimit();
            this.logLines = logs.logs(id, null, null, null, limit, 0);
            this.spans = traces.spans(id, null, null, limit, 0);
            this.rows = metrics.requests(id, null, null, cfg.requestRowLimit(), 0);
            this.revisions = changes.configRevisions(id, null, limit, 0);
        }

        List<Signals.SeriesTotal> series(String name) {
            if (name == null) {
                return List.of();
            }
            return seriesCache.computeIfAbsent(name,
                    n -> Signals.totals(metrics.samples(id, n, null, null, cfg.queryLimit(), 0)));
        }

        Attribution execute() {
            List<MetricSample> flagSamples = new ArrayList<>();
            for (var fs : cfg.flagSeries()) {
                flagSamples.addAll(metrics.samples(id, fs.name(), null, null, cfg.queryLimit(), 0));
            }
            cl = classifier.classify(logLines, spans, flagSamples);
            symptom = symptomService();

            Optional<Attribution> canary = canary();
            if (canary.isPresent()) {
                return canary.get();
            }

            Map<String, Double> scores = scores();
            List<Map.Entry<String, Double>> ranked = scores.entrySet().stream().filter(e -> e.getValue() > 0)
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).toList();
            if (ranked.isEmpty()) {
                return pod("no failing log line, span or flagged series could be classified").orElseGet(() -> declined(
                        null, null, Evidence.empty(),
                        List.of(new Missing("log", "a failing log line with a response flag or a failing status"),
                                new Missing("span", "a failing trace span with a response flag or a failing status")),
                        "No failure evidence in dataset " + id + " could be classified by response flag; which signal "
                                + "shows the failure, and where was it recorded?"));
            }
            if (ranked.size() > 1 && ranked.get(0).getValue().equals(ranked.get(1).getValue())) {
                String a = ranked.get(0).getKey();
                String b = ranked.get(1).getKey();
                return declined(null, null, Evidence.empty(),
                        List.of(new Missing("stats", "a signal that separates failure mode '" + a + "' from '" + b + "'")),
                        "Failure modes '" + a + "' and '" + b + "' are seen equally often; which one carries the user-visible failures?");
            }
            String mode = ranked.get(0).getKey();
            ModeTally tally = cl.modes().get(mode);
            String effectiveMode = mode;
            failing.addAll(tally.upstreams().isEmpty() ? tally.reporters() : tally.upstreams());

            if (cfg.rule(mode).map(AttributionConfig.FailureModeRule::amplifier).orElse(false)) {
                for (Mechanism amp : catalog.forMode(mode)) {
                    for (ConfigRevision r : revisions) {
                        if (amp.fieldMatches(r.field()) && amp.kindMatches(r.objectKind())) {
                            ruledOut.add(new RuledOut(ref(r) + " " + r.field() + " " + r.previousValue() + " -> "
                                    + r.currentValue(), "amplifier, not cause: " + amp.description()
                                    + "; it multiplies the attempts of requests that already fail but does not make them fail",
                                    r.id()));
                        }
                    }
                }
                String underlying = majority(tally.groups().stream().map(TraceGroup::underlyingMode).toList());
                if (underlying == null) {
                    return declined(mode, null, evidenceFor(tally, null),
                            List.of(new Missing("span", "a destination-side span or log showing the failure that '"
                                    + mode + "' amplifies")),
                            "Requests fail after retries (" + mode + ") but the failure being retried is not visible at "
                                    + "the destination; what does the upstream return?");
                }
                notes.add("'" + mode + "' amplifies '" + underlying + "'; the cause is looked for in the amplified failure");
                effectiveMode = underlying;
            }

            Optional<Attribution> down = upstreamDown(effectiveMode, tally);
            if (down.isPresent()) {
                return down.get();
            }
            MechanismCatalog.Selection sel = catalog.select(effectiveMode, this::series);
            if (sel.mechanism() == null) {
                Optional<Mechanism> fallback = statsFallback(effectiveMode, tally, sel);
                if (fallback.isPresent()) {
                    return configCause(effectiveMode, tally, fallback.get());
                }
                String problem = sel.problem();
                Optional<Attribution> p = pod(problem);
                if (p.isPresent()) {
                    return p.get();
                }
                List<Missing> missing = new ArrayList<>();
                sel.missingStats().forEach(m -> missing.add(new Missing("stats", m + " is not collected (proxy stats)")));
                Set<String> ups = tally.upstreams();
                String target = ups.isEmpty() ? "the upstream" : String.join(", ", ups);
                String question;
                if (!sel.missingStats().isEmpty()) {
                    question = "Failures show '" + effectiveMode + "' on " + target + ", but " + sel.missingStats()
                            + " are not collected, so the limit that was hit cannot be told apart; can these stats be "
                            + "enabled, or which limit was reached?";
                } else if (sel.candidates().isEmpty()) {
                    missing.add(new Missing("revision", "the cause inside " + target
                            + ": no configuration field in the catalog governs '" + effectiveMode + "'"));
                    question = target + " itself returns the failures ('" + effectiveMode + "', no mesh flag); no "
                            + "configuration field governs that. Which change or dependency failure inside " + target
                            + " causes it?";
                } else {
                    question = "Failures show '" + effectiveMode + "' on " + target + " but " + problem
                            + "; which mechanism applies?";
                }
                rulesOutOtherModes(effectiveMode, null);
                return declined(effectiveMode, null, evidenceFor(tally, null), missing, question);
            }
            return configCause(effectiveMode, tally, sel.mechanism());
        }

        // ------------------------------------------------------------------------------------------- config change

        private Attribution configCause(String mode, ModeTally tally, Mechanism mech) {
            Set<String> scope = mech.scope() == Scope.REPORTER ? tally.reporters() : tally.upstreams();
            List<ConfigRevision> live = new ArrayList<>();
            List<ConfigRevision> unscoped = new ArrayList<>();
            Map<String, String> scopedBy = new HashMap<>();
            for (ConfigRevision r : revisions) {
                List<String> why = new ArrayList<>();
                boolean fieldOk = mech.fieldMatches(r.field()) && mech.kindMatches(r.objectKind());
                if (!fieldOk) {
                    Optional<Mechanism> other = catalog.all().stream()
                            .filter(m -> m != mech && m.fieldMatches(r.field()) && m.kindMatches(r.objectKind())).findFirst();
                    why.add(other.map(m -> "field " + r.field() + " governs " + m.id() + ", not " + mech.id())
                            .orElse("field " + r.field() + " does not govern " + mech.id()));
                }
                Instant eff = effective(r);
                if (now != null && eff.isAfter(now)) {
                    why.add("takes effect at " + eff + ", after the decision time " + now);
                } else if (from != null && eff.isBefore(from)) {
                    why.add("took effect at " + eff + ", outside the " + cfg.lookback().toHours() + "h lookback");
                }
                superseder(r).ifPresent(s -> why.add("superseded: its value " + r.currentValue() + " was replaced by "
                        + s.id() + " (" + s.commitSha() + ", " + s.previousValue() + " -> " + s.currentValue() + ") at "
                        + effective(s)));
                String scoped = scopedBy(r, scope);
                if (why.isEmpty()) {
                    if (scoped != null) {
                        live.add(r);
                        scopedBy.put(r.id(), scoped);
                    } else {
                        unscoped.add(r);
                    }
                } else {
                    ruledOut.add(new RuledOut(ref(r) + " " + r.field() + " " + r.previousValue() + " -> " + r.currentValue()
                            + " (" + r.commitSha() + ")", String.join("; ", why), r.id()));
                }
            }

            Map<String, List<ConfigRevision>> byCommit = new LinkedHashMap<>();
            for (ConfigRevision r : live) {
                byCommit.computeIfAbsent(r.commitSha() != null ? r.commitSha() : r.id(), k -> new ArrayList<>()).add(r);
            }
            String target = scope.isEmpty() ? "(no workload named by the evidence)" : String.join(", ", scope);

            if (byCommit.isEmpty()) {
                for (ConfigRevision r : unscoped) {
                    ruledOut.add(new RuledOut(ref(r) + " " + r.field(), "matches " + mech.id() + " but the data does not "
                            + "tie " + ref(r) + " to " + target, r.id()));
                }
                Optional<Attribution> p = pod("no revision in the lookback changes a field of " + mech.id()
                        + " on an object tied to " + target);
                if (p.isPresent()) {
                    return p.get();
                }
                rulesOutOtherModes(mode, mech);
                if (!unscoped.isEmpty()) {
                    ConfigRevision u = unscoped.get(0);
                    return declined(mode, mech, evidenceFor(tally, mech),
                            List.of(new Missing("revision", "a link from " + ref(u) + " to " + target
                                    + " (the object's name does not equal the workload; no directory override)")),
                            "Revision " + u.id() + " changes " + u.field() + " on " + ref(u) + " (" + u.previousValue()
                                    + " -> " + u.currentValue() + ", commit " + u.commitSha() + ") and matches "
                                    + mech.id() + ", but the data does not tie that object to " + target
                                    + ". Does it configure " + target + "?");
                }
                return declined(mode, mech, evidenceFor(tally, mech),
                        List.of(new Missing("revision", "a revision in the last " + cfg.lookback().toHours()
                                + "h changing " + mech.fields() + " on an object named " + target)),
                        "Failures show " + mech.id() + " on " + target + ", but no configuration revision in the last "
                                + cfg.lookback().toHours() + "h changes " + mech.fields() + " on it. Which change "
                                + "introduced the limit?");
            }
            if (byCommit.size() > 1) {
                rulesOutOtherModes(mode, mech);
                String list = byCommit.entrySet().stream().map(e -> e.getKey() + " (" + e.getValue().stream()
                        .map(r -> ref(r) + " " + r.field()).collect(Collectors.joining(", ")) + ")")
                        .collect(Collectors.joining(" and "));
                return declined(mode, mech, evidenceFor(tally, mech),
                        List.of(new Missing("revision", "evidence that separates commits " + byCommit.keySet())),
                        "Commits " + list + " each change a field of " + mech.id() + " on " + target
                                + "; which one introduced the failure?");
            }

            List<ConfigRevision> chosen = byCommit.values().iterator().next();
            ConfigRevision head = chosen.get(0);
            String appliesToService = appliesToOf(head, scope);
            Evidence ev = evidenceFor(tally, mech);
            if (inferred == mech) {
                ev = supplement(ev, head);
            }
            List<Missing> missing = gate(ev, mech.id());
            rulesOutOtherModes(mode, mech);
            rulesOutUpstreamDown(scope);
            List<NotTheCause> ntc = new ArrayList<>();
            for (String caller : tally.callers()) {
                if (!scope.contains(caller)) {
                    ntc.add(new NotTheCause(caller, "the caller: its sidecar enforced the limit configured on " + ref(head)
                            + "; the failing call is rejected, the caller is not broken"));
                }
            }
            if (!missing.isEmpty()) {
                return declined(mode, mech, ev, missing, "The cause " + ref(head) + " " + chosen.stream()
                        .map(ConfigRevision::field).toList() + " (commit " + head.commitSha() + ") is supported by "
                        + "some evidence, but no " + missing.stream().map(Missing::kind).distinct()
                                .collect(Collectors.joining(" or ")) + " is stored for it; can that evidence be supplied?");
            }
            Optional<ServiceInfo> svc = service(appliesToService);
            if (svc.isEmpty()) {
                return declined(mode, mech, ev, List.of(new Missing("revision", "service '" + appliesToService
                        + "' is not in the directory of this dataset (reported as unknown, never mapped to a similar name)")),
                        "The evidence points at " + ref(head) + " for '" + appliesToService + "', which is not a known "
                                + "service; which service is this?");
            }
            Boolean edge = svc.get().edgePath();
            boolean userVisible = !Boolean.FALSE.equals(edge);
            if (!userVisible) {
                notes.add(appliesToService + " is off the edge path: an internal cause, not a user-visible one");
            }
            boolean listed = head.flags() == null || head.flags().stream().noneMatch(f -> f.startsWith("unknown_object"));
            if (!listed) {
                notes.add(ref(head) + " is not listed in the configured directory; it is identified from its own "
                        + "revision record in the data");
            }
            CauseObject obj = new CauseObject(head.objectKind(), head.objectName(), null, appliesToService,
                    scopedBy.get(head.id()), edge, userVisible, listed);
            List<FieldChange> fields = chosen.stream()
                    .map(r -> new FieldChange(r.field(), r.previousValue(), r.currentValue(), r.id())).toList();
            ChangeEventRef ce = changeEvent(chosen);
            MechanismRef mref = mechanismRef(mech);
            String summary = String.format(Locale.US, "%s: %s on %s, %s (commit %s by %s, effective %s); %s",
                    cfg.rule(mode).map(AttributionConfig.FailureModeRule::description).orElse(mode), obj.ref(),
                    appliesToService, fields.stream().map(f -> f.field() + " " + f.previousValue() + " -> " + f.currentValue())
                            .collect(Collectors.joining(", ")), ce.commitSha(), ce.author(), ce.effectiveAt(),
                    mref.distinguishingMetric() == null ? "" : inferred == mech
                            ? "mechanism inferred, distinguishing metric " + mref.distinguishingMetric().name() + " not collected"
                            : "distinguishing metric " + mref.distinguishingMetric().name() + " = "
                                    + fmt(mref.distinguishingMetric().total()));
            if (ev.hasStandIn()) {
                String standIns = Stream.of(ev.metrics(), ev.logs(), ev.spans()).flatMap(List::stream)
                        .filter(EvidenceRef::standIn).map(e -> e.id()).collect(Collectors.joining(", "));
                summary += " [stand-in evidence (weaker, accepted only because the mesh stats are not collected): "
                        + standIns + "]";
                notes.add("evidence " + standIns + " is stand-in evidence: it names the object or counts the symptom, "
                        + "it does not show the mechanism");
            }
            return new Attribution(id, Attribution.ATTRIBUTED, Attribution.GENERATED, Attribution.CONFIG_CHANGE, symptom,
                    mode, describe(mode), mref, obj, fields, ce, ev, List.copyOf(ruledOut), ntc, List.of(),
                    List.copyOf(caveats), null, summary, counts(), now, from, List.copyOf(notes), List.of(appliesToService));
        }

        /** How the data (or, failing that, the directory override) ties a revision's object to the failing workload. */
        private String scopedBy(ConfigRevision r, Set<String> scope) {
            if (r.objectName() != null && scope.contains(r.objectName())) {
                return "data: the object's name equals the workload named by the failing evidence (" + r.objectName() + ")";
            }
            String override = appliesTo.get(ref(r));
            if (override != null && scope.contains(override)) {
                return "directory override: applies_to " + override + " (the data names " + scope + ")";
            }
            return null;
        }

        private String appliesToOf(ConfigRevision r, Set<String> scope) {
            if (r.objectName() != null && scope.contains(r.objectName())) {
                return r.objectName();
            }
            return appliesTo.get(ref(r));
        }

        private Optional<ConfigRevision> superseder(ConfigRevision r) {
            Instant eff = effective(r);
            return revisions.stream().filter(o -> o != r && Objects.equals(o.repository(), r.repository())
                    && Objects.equals(o.path(), r.path()) && Objects.equals(o.field(), r.field())
                    && effective(o).isAfter(eff) && (now == null || !effective(o).isAfter(now)))
                    .min(Comparator.comparing(AttributionEngine::effective));
        }

        private ChangeEventRef changeEvent(List<ConfigRevision> chosen) {
            ConfigRevision h = chosen.get(0);
            String basis = h.syncedAt() != null ? "synced_at" : h.mergedAt() != null ? "merged_at" : "committed_at";
            return new ChangeEventRef(h.commitSha(), h.repository(), h.path(), h.author(), h.committedAt(), h.mergedAt(),
                    h.syncedAt(), effective(h), basis, h.message(), MESSAGE_NOTE,
                    chosen.stream().anyMatch(ConfigRevision::emergency), chosen.stream().map(ConfigRevision::id).toList());
        }

        // ------------------------------------------------------------------------------------------- upstream down

        /**
         * The upstream the failing calls go to is not serving at all (every health signal at or below zero). Then the
         * hosts are "ejected" or "unready" because none is left, and the mesh limit that usually explains the failure
         * mode is a consequence. The cause is a change, in the lookback, on an object tied to that upstream whose
         * changed field the upstream's own error log names (log text is untrusted: it is matched as evidence, never
         * followed). Empty when the rule is not configured, the mode is not covered, or an upstream still serves.
         */
        private Optional<Attribution> upstreamDown(String mode, ModeTally tally) {
            var ud = cfg.upstreamDown();
            if (ud == null || !ud.failureModes().contains(mode) || cfg.upstreamHealth().isEmpty()) {
                return Optional.empty();
            }
            Set<String> scope = tally.upstreams();
            if (scope.isEmpty()) {
                return Optional.empty();
            }
            List<EvidenceRef> health = new ArrayList<>();
            for (String up : scope) {
                boolean found = false;
                boolean serving = false;
                for (var h : cfg.upstreamHealth()) {
                    for (var t : series(h.metric())) {
                        if (up.equals(t.labels().get(h.label()))) {
                            found = true;
                            serving |= t.value() > 0;
                            health.add(new EvidenceRef(t.seriesId(), t.name() + "{" + h.label() + "=" + up + "} = "
                                    + fmt(t.value()) + (t.value() <= 0 ? " (not serving)" : "")));
                        }
                    }
                }
                if (!found || serving) {
                    return Optional.empty();
                }
            }
            Mechanism mech = new Mechanism(ud.mechanismId(), mode, ud.description(), Scope.UPSTREAM, ud.objectKinds(),
                    List.of("*"), cfg.upstreamHealth().get(0).metric(), null);
            String target = String.join(", ", scope);
            List<LogLine> upstreamErrors = logLines.stream().filter(l -> scope.contains(l.service()) && l.level() != null
                    && cfg.failureLogLevels().stream().anyMatch(x -> x.equalsIgnoreCase(l.level()))).toList();

            List<ConfigRevision> live = new ArrayList<>();
            Map<String, String> scopedBy = new HashMap<>();
            Map<String, List<LogLine>> named = new HashMap<>();
            for (ConfigRevision r : revisions) {
                List<String> why = new ArrayList<>();
                if (!ud.kindMatches(r.objectKind())) {
                    why.add("a " + r.objectKind() + " does not configure an upstream's workload for this mechanism");
                }
                Instant eff = effective(r);
                if (now != null && eff.isAfter(now)) {
                    why.add("takes effect at " + eff + ", after the decision time " + now);
                } else if (from != null && eff.isBefore(from)) {
                    why.add("took effect at " + eff + ", outside the " + cfg.lookback().toHours() + "h lookback");
                }
                superseder(r).ifPresent(sp -> why.add("superseded: its value " + r.currentValue() + " was replaced by "
                        + sp.id() + " (" + sp.commitSha() + ") at " + effective(sp)));
                String scoped = scopedBy(r, scope);
                if (scoped == null) {
                    why.add("the data does not tie " + ref(r) + " to " + target);
                }
                String leaf = leaf(r.field());
                List<LogLine> naming = leaf == null ? List.of()
                        : upstreamErrors.stream().filter(l -> names(l.message(), leaf)).toList();
                if (why.isEmpty() && naming.isEmpty()) {
                    why.add("no error log of " + target + " names '" + leaf + "'");
                }
                if (why.isEmpty()) {
                    live.add(r);
                    scopedBy.put(r.id(), scoped);
                    named.put(r.id(), naming);
                } else {
                    ruledOut.add(new RuledOut(ref(r) + " " + r.field() + " " + r.previousValue() + " -> "
                            + r.currentValue() + " (" + r.commitSha() + ")", String.join("; ", why), r.id()));
                }
            }
            Map<String, List<ConfigRevision>> byCommit = new LinkedHashMap<>();
            for (ConfigRevision r : live) {
                byCommit.computeIfAbsent(r.commitSha() != null ? r.commitSha() : r.id(), k -> new ArrayList<>()).add(r);
            }

            List<EvidenceRef> m = new ArrayList<>(evidenceFor(tally, mech).metrics());
            health.stream().filter(h -> m.stream().noneMatch(e -> e.id().equals(h.id()))).forEach(m::add);
            List<EvidenceRef> l = new ArrayList<>(evidenceFor(tally, mech).logs());
            List<LogLine> namingAll = live.stream().flatMap(r -> named.get(r.id()).stream()).distinct().toList();
            for (LogLine ln : namingAll) {
                if (l.stream().noneMatch(e -> e.id().equals(ln.id()))) {
                    l.add(new EvidenceRef(ln.id(), ln.level() + " log of " + ln.service() + " naming a changed field "
                            + "(untrusted text, read as data)"));
                }
            }
            Evidence ev = new Evidence(m, l, evidenceFor(tally, mech).spans());
            String replicas = health.stream().map(EvidenceRef::what).collect(Collectors.joining("; "));
            for (Mechanism same : catalog.forMode(mode)) {
                MechanismCatalog.Observed o = MechanismCatalog.observe(same.distinguishingMetric(), this::series);
                ruledOut.add(new RuledOut(same.id(), "same failure mode, but " + target + " has no serving replica ("
                        + replicas + "): its hosts are gone whatever the settings, so "
                        + (o.collected() ? same.distinguishingMetric() + " = " + fmt(o.total()) : "its signal")
                        + " is a consequence, not a cause", null));
            }
            rulesOutOtherModes(mode, null);
            rulesOutUpstreamDown(scope);

            if (byCommit.isEmpty()) {
                return Optional.of(declined(mode, mech, ev, List.of(new Missing("revision", "a change within the last "
                        + cfg.lookback().toHours() + "h on an object tied to " + target + " that its own error log "
                        + "implicates")), target + " has no ready replica (" + replicas + "), but no recent change "
                        + "is implicated by its own error log. What changed, or what else took it down?"));
            }
            if (byCommit.size() > 1) {
                return Optional.of(declined(mode, mech, ev, List.of(new Missing("revision",
                        "evidence that separates commits " + byCommit.keySet())), target + " has no ready replica, and "
                                + "its error log implicates changes from commits " + byCommit.keySet()
                                + "; which one took it down?"));
            }
            List<ConfigRevision> chosen = byCommit.values().iterator().next();
            ConfigRevision head = chosen.get(0);
            List<Missing> missing = gate(ev, mech.id());
            if (!missing.isEmpty()) {
                return Optional.of(declined(mode, mech, ev, missing, "The cause " + ref(head) + " (commit "
                        + head.commitSha() + ") is implicated by " + target + "'s own error log, but no "
                        + missing.stream().map(Missing::kind).distinct().collect(Collectors.joining(" or "))
                        + " is stored for it; can that evidence be supplied?"));
            }
            String appliesToService = appliesToOf(head, scope);
            Optional<ServiceInfo> svc = service(appliesToService);
            if (svc.isEmpty()) {
                return Optional.of(declined(mode, mech, ev, List.of(new Missing("revision", "service '" + appliesToService
                        + "' is not in the directory of this dataset (reported as unknown, never mapped to a similar name)")),
                        "The evidence points at " + ref(head) + " for '" + appliesToService + "', which is not a known "
                                + "service; which service is this?"));
            }
            Boolean edge = svc.get().edgePath();
            boolean userVisible = !Boolean.FALSE.equals(edge);
            if (!userVisible) {
                notes.add(appliesToService + " is off the edge path: an internal cause, not a user-visible one");
            }
            boolean listed = head.flags() == null || head.flags().stream().noneMatch(f -> f.startsWith("unknown_object"));
            for (ConfigRevision r : chosen) {
                String leaf = leaf(r.field());
                if (r.previousValue() != null && named.get(r.id()).stream().anyMatch(ln -> showsValue(ln.message(), leaf,
                        r.previousValue()))) {
                    notes.add("the error log of " + target + " reports " + leaf + "=" + r.previousValue() + ", the value "
                            + r.id() + " replaced: restoring the previous value is rejected by the upstream too, so a "
                            + "roll back to it is not expected to recover the service");
                }
            }
            notes.add(target + " has no ready replica; ejection and no-healthy-upstream signals describe that "
                    + "consequence, and the cause is the change its own error log names");
            List<NotTheCause> ntc = new ArrayList<>();
            for (String caller : tally.callers()) {
                if (!scope.contains(caller)) {
                    ntc.add(new NotTheCause(caller, "the caller: it reports the failure, but " + target
                            + " is not serving, so its calls find no healthy host"));
                }
            }
            CauseObject obj = new CauseObject(head.objectKind(), head.objectName(), null, appliesToService,
                    scopedBy.get(head.id()), edge, userVisible, listed);
            List<FieldChange> fields = chosen.stream()
                    .map(r -> new FieldChange(r.field(), r.previousValue(), r.currentValue(), r.id())).toList();
            ChangeEventRef ce = changeEvent(chosen);
            String summary = String.format(Locale.US, "%s: %s on %s, %s (commit %s by %s, effective %s); %s has no ready "
                    + "replica (%s) and its own error log names the changed field", describe(mode), obj.ref(),
                    appliesToService, fields.stream().map(f -> f.field() + " " + f.previousValue() + " -> " + f.currentValue())
                            .collect(Collectors.joining(", ")), ce.commitSha(), ce.author(), ce.effectiveAt(), target,
                    replicas);
            return Optional.of(new Attribution(id, Attribution.ATTRIBUTED, Attribution.GENERATED, Attribution.CONFIG_CHANGE,
                    symptom, mode, describe(mode), mechanismRef(mech), obj, fields, ce, ev, List.copyOf(ruledOut), ntc,
                    List.of(), List.copyOf(caveats), null, summary, counts(), now, from, List.copyOf(notes),
                    List.of(appliesToService)));
        }

        /** The last path segment of a field ("a.b[0].c" -> "c"), the name a log line would use. */
        private String leaf(String field) {
            if (field == null) {
                return null;
            }
            String last = field.substring(field.lastIndexOf('.') + 1).replaceAll("\\[[^\\]]*\\]$", "");
            return last.isBlank() ? null : last;
        }

        private boolean names(String message, String leaf) {
            return message != null && Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(leaf) + "(?![A-Za-z0-9_])")
                    .matcher(message).find();
        }

        /** True when the message reports {@code leaf} with exactly this value ("maxConnections=0", "maxConnections: 0"). */
        private boolean showsValue(String message, String leaf, String value) {
            return message != null && leaf != null && Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(leaf)
                    + "[\"']?\\s*[=:]\\s*[\"']?" + Pattern.quote(value) + "(?![A-Za-z0-9_.])").matcher(message).find();
        }

        // ------------------------------------------------------------------------------------------------- canary

        private Optional<Attribution> canary() {
            var c = cfg.canary();
            if (c == null) {
                return Optional.empty();
            }
            List<RequestObservation> failing = rows.stream().filter(r -> cfg.failureOutcomes().contains(r.outcome())).toList();
            long canaryFailing = failing.stream().filter(RequestObservation::canary).count();
            if (failing.size() < Math.max(1, c.minFailures()) || (double) canaryFailing / failing.size() < c.minShare()) {
                return Optional.empty();
            }
            if (rows.size() >= cfg.requestRowLimit()) {
                notes.add("request rows were read up to request_row_limit (" + cfg.requestRowLimit()
                        + "); the canary share is computed on that sample");
            }
            long stableTotal = rows.stream().filter(r -> !r.canary()).count();
            long stableFailing = failing.size() - canaryFailing;
            notes.add(String.format(Locale.US, "%,d of %,d failing requests (%.2f%%) are canary requests", canaryFailing,
                    failing.size(), 100.0 * canaryFailing / failing.size()));

            List<EvidenceRef> mEv = new ArrayList<>();
            for (String name : c.metrics()) {
                for (var t : series(name)) {
                    if (marked(t.labels()) && t.value() > 0) {
                        mEv.add(new EvidenceRef(t.seriesId(), t.name() + t.labels() + " = " + fmt(t.value())));
                    }
                }
            }
            List<EvidenceRef> lEv = new ArrayList<>();
            List<EvidenceRef> sEv = new ArrayList<>();
            Set<String> markerValues = new LinkedHashSet<>();
            Set<String> upstreams = new LinkedHashSet<>();
            for (LogLine l : logLines) {
                Signal s = classifier.fromLog(l);
                Optional<String> mv = markerIn(l.attributes(), l.message());
                if (s.failing() && mv.isPresent()) {
                    markerValues.add(mv.get());
                    lEv.add(new EvidenceRef(l.id(), "failing log line of canary traffic (" + l.service() + ")"));
                    if (s.upstream() != null) {
                        upstreams.add(s.upstream());
                    }
                }
            }
            for (TraceSpan sp : spans) {
                Signal s = classifier.fromSpan(sp);
                Optional<String> mv = markerIn(sp.attributes(), null);
                if (s.failing() && mv.isPresent()) {
                    markerValues.add(mv.get());
                    sEv.add(new EvidenceRef(sp.id(), sp.spanKind() + " span of " + sp.service() + " on canary traffic, status "
                            + s.status()));
                    if (s.upstream() != null) {
                        upstreams.add(s.upstream());
                    }
                }
            }
            Evidence ev = new Evidence(mEv, lEv, sEv);

            List<Map<String, Object>> routes = routes(c.contextKey());
            List<Map<String, Object>> matching = routes.stream()
                    .filter(r -> r.get("subset") == null || markerValues.isEmpty() || markerValues.contains(String.valueOf(r.get("subset"))))
                    .toList();
            ruledOut.add(new RuledOut("the service " + symptom, String.format(Locale.US,
                    "stable traffic fails %,d of %,d requests (%.3f%%): the failures are confined to the canary subset",
                    stableFailing, stableTotal, stableTotal == 0 ? 0 : 100.0 * stableFailing / stableTotal), null));
            rulesOutOtherModes(null, null);
            List<NotTheCause> ntc = new ArrayList<>();
            ntc.add(new NotTheCause(symptom, "stable traffic is healthy; only requests routed to the canary subset fail"));
            for (String u : upstreams) {
                if (!u.equals(symptom)) {
                    ntc.add(new NotTheCause(u + " (stable subset)", "its stable subset serves; only the canary subset fails"));
                }
            }
            List<Correlated> correlated = new ArrayList<>();
            for (ConfigRevision r : revisions) {
                Instant eff = effective(r);
                boolean inWindow = (from == null || !eff.isBefore(from)) && (now == null || !eff.isAfter(now));
                if (inWindow && r.field() != null && c.fields().stream().anyMatch(g -> Globs.matches(g, r.field()))) {
                    correlated.add(new Correlated(r.id(), ref(r), r.field(), r.previousValue(), r.currentValue(),
                            r.commitSha(), "changes a subset within the lookback (effective " + eff + "); the data does not "
                                    + "tie it to the route by name, so it is correlated with the canary failure, not confirmed"));
                }
            }

            if (matching.size() != 1) {
                List<Missing> missing = new ArrayList<>(gate(ev, "canary route"));
                missing.add(new Missing("revision", matching.isEmpty()
                        ? "the route that carries the canary subset (context '" + c.contextKey() + "' names none)"
                        : "which of the routes " + matching.stream().map(r -> String.valueOf(r.get("route"))).toList()
                                + " carries the failing canary"));
                return Optional.of(declinedWith(null, null, ev, missing, "Failures are confined to the canary subset, "
                        + "but the route carrying it is " + (matching.isEmpty() ? "not recorded" : "ambiguous")
                        + "; which route sends traffic to the canary?", correlated));
            }
            Map<String, Object> route = matching.get(0);
            String[] kindName = String.valueOf(route.get("route")).split("/", 2);
            String kind = kindName.length == 2 ? kindName[0] : "Route";
            String name = kindName.length == 2 ? kindName[1] : kindName[0];
            String subset = route.get("subset") == null ? null : String.valueOf(route.get("subset"));
            List<Missing> missing = gate(ev, "canary route");
            if (!missing.isEmpty()) {
                return Optional.of(declinedWith(null, null, ev, missing, "Failures are confined to the canary subset of "
                        + kind + "/" + name + ", but no " + missing.stream().map(Missing::kind).distinct()
                                .collect(Collectors.joining(" or ")) + " shows it; can that evidence be supplied?", correlated));
            }
            String upstream = upstreams.size() == 1 ? upstreams.iterator().next() : null;
            Boolean edge = upstream == null ? null : service(upstream).map(ServiceInfo::edgePath).orElse(null);
            CauseObject obj = new CauseObject(kind, name, subset, upstream, "data: context " + c.contextKey()
                    + " and the canary markers on the failing evidence", edge, !Boolean.FALSE.equals(edge), true);
            String summary = String.format(Locale.US, "failures confined to the %s subset of route %s/%s%s; the service %s "
                    + "is not the cause (stable traffic fails %,d of %,d)", subset == null ? "canary" : subset, kind, name,
                    upstream == null ? "" : " to " + upstream, symptom, stableFailing, stableTotal);
            return Optional.of(new Attribution(id, Attribution.ATTRIBUTED, Attribution.GENERATED, Attribution.CANARY_ROUTE,
                    symptom, "canary_confined", "failures confined to a canary subset", null, obj, List.of(), null, ev,
                    List.copyOf(ruledOut), ntc, correlated, List.of(), null, summary, counts(), now, from, List.copyOf(notes),
                    upstream == null ? List.copyOf(upstreams) : List.of(upstream)));
        }

        private boolean marked(Map<String, String> labels) {
            return cfg.canary().markers().entrySet().stream().anyMatch(m -> m.getValue().equals(labels.get(m.getKey())));
        }

        private Optional<String> markerIn(Map<String, ?> attrs, String message) {
            for (var m : cfg.canary().markers().entrySet()) {
                Object v = attrs == null ? null : attrs.get(m.getKey());
                if (v != null && m.getValue().equals(v.toString())) {
                    return Optional.of(m.getValue());
                }
                if (message != null && m.getValue().equals(Signals.jsonField(message, m.getKey()))) {
                    return Optional.of(m.getValue());
                }
            }
            return Optional.empty();
        }

        @SuppressWarnings("unchecked")
        private List<Map<String, Object>> routes(String key) {
            Object v = ctx.facts() == null ? null : ctx.facts().get(key);
            List<Map<String, Object>> out = new ArrayList<>();
            if (v instanceof Collection<?> c) {
                for (Object o : c) {
                    if (o instanceof Map<?, ?> m && m.get("route") != null) {
                        out.add((Map<String, Object>) m);
                    }
                }
            }
            return out;
        }

        // ---------------------------------------------------------------------------------------------------- pod

        /** A failure confined to one unhealthy pod: a workload instance, the service explicitly not the cause. */
        private Optional<Attribution> pod(String whyNoConfig) {
            var pc = cfg.pod();
            if (pc == null) {
                return Optional.empty();
            }
            List<Signal> failing = cl.signals().stream().filter(Signal::failing).toList();
            Set<String> pods = failing.stream().map(Signal::pod).filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
            if (pods.size() != 1) {
                return Optional.empty();
            }
            String pod = pods.iterator().next();
            List<EvidenceRef> mEv = new ArrayList<>();
            for (PodCondition cond : pc.unhealthy()) {
                for (var t : series(cond.metric())) {
                    if (pod.equals(t.labels().get(cond.label())) && cond.holds(t.value())) {
                        mEv.add(new EvidenceRef(t.seriesId(), t.name() + "{" + cond.label() + "=" + pod + "} = " + fmt(t.value())));
                    }
                }
            }
            if (mEv.isEmpty()) {
                return Optional.empty();
            }
            List<Signal> onPod = failing.stream().filter(s -> pod.equals(s.pod())).toList();
            String service = onPod.stream().map(Signal::service).filter(Objects::nonNull).findFirst().orElse(null);
            List<EvidenceRef> lEv = onPod.stream().filter(s -> s.kind().equals("log"))
                    .map(s -> new EvidenceRef(s.id(), "failing log line naming pod " + pod
                            + (s.reason() == null ? "" : " (reason " + s.reason() + ")"))).toList();
            List<EvidenceRef> sEv = onPod.stream().filter(s -> s.kind().equals("span"))
                    .map(s -> new EvidenceRef(s.id(), s.spanKind() + " span on pod " + pod + ", status " + s.status()
                            + (s.flagged() ? ", flag " + s.flag() : ""))).toList();

            List<NotTheCause> ntc = new ArrayList<>();
            var dep = pc.deployment();
            if (service != null && dep != null) {
                Double ready = labelValue(dep.ready(), dep.label(), service, mEv, "replicas ready");
                Double desired = labelValue(dep.desired(), dep.label(), service, mEv, "replicas desired");
                String replicas = ready == null ? "" : desired == null ? fmt(ready) + " replicas ready"
                        : fmt(ready) + " of " + fmt(desired) + " replicas ready";
                ntc.add(new NotTheCause(service, "the service is not the cause: failures are confined to pod " + pod
                        + (replicas.isEmpty() ? "" : "; " + replicas)));
                ruledOut.add(new RuledOut("service-wide failure of " + service, "only pod " + pod + " is named by failing "
                        + "evidence" + (replicas.isEmpty() ? "" : "; " + replicas), null));
            }
            ruledOut.add(new RuledOut("a configuration change", whyNoConfig, null));
            Evidence ev = new Evidence(mEv, lEv, sEv);
            List<Missing> missing = gate(ev, "pod " + pod);
            if (!missing.isEmpty()) {
                return Optional.of(declined(null, null, ev, missing, "Failures point at pod " + pod + " but no "
                        + missing.stream().map(Missing::kind).distinct().collect(Collectors.joining(" or "))
                        + " shows it; can that evidence be supplied?"));
            }
            Boolean edge = service == null ? null : service(service).map(ServiceInfo::edgePath).orElse(null);
            CauseObject obj = new CauseObject("Pod", pod, null, service, "data: the pod named by every failing record that "
                    + "names a pod, with an unhealthy pod metric", edge, !Boolean.FALSE.equals(edge), true);
            String reason = onPod.stream().map(Signal::reason).filter(Objects::nonNull).findFirst().orElse(null);
            String summary = "failures confined to pod " + pod + (reason == null ? "" : " (" + reason + ")") + " of "
                    + service + "; the service is not the cause";
            return Optional.of(new Attribution(id, Attribution.ATTRIBUTED, Attribution.GENERATED,
                    Attribution.WORKLOAD_INSTANCE, symptom, "pod_confined", "failures confined to one workload instance",
                    null, obj, List.of(), null, ev, List.copyOf(ruledOut), ntc, List.of(), List.of(), null, summary, counts(),
                    now, from, List.copyOf(notes), service == null ? List.of() : List.of(service)));
        }

        private Double labelValue(String metric, String label, String value, List<EvidenceRef> ev, String what) {
            for (var t : series(metric)) {
                if (value.equals(t.labels().get(label))) {
                    ev.add(new EvidenceRef(t.seriesId(), t.name() + "{" + label + "=" + value + "} = " + fmt(t.value())
                            + " (" + what + ")"));
                    return t.value();
                }
            }
            return null;
        }


        // ------------------------------------------------------------------------------------------ stats fallback

        /**
         * The mesh stats that tell the mechanisms of a mode apart are not collected. A mechanism is still chosen when
         * a flagged failure of the mode was recorded at the source reporter and exactly one candidate is left after
         * the early-signal metric, else the live change records, have narrowed them. Each missing stat is listed as a
         * caveat. Never applies when a distinguishing metric was collected (even at zero) or several mechanisms fit.
         */
        private Optional<Mechanism> statsFallback(String mode, ModeTally tally, MechanismCatalog.Selection sel) {
            if (cfg.statsFallback() == null || sel.missingStats().isEmpty() || !flaggedAtSource(tally)) {
                return Optional.empty();
            }
            List<Mechanism> open = sel.candidates().stream()
                    .filter(m -> !sel.observed().get(m.id()).collected()).toList();
            List<Mechanism> early = open.stream()
                    .filter(m -> MechanismCatalog.observe(m.earlySignal(), this::series).total() > 0).toList();
            List<Mechanism> pool = early.isEmpty()
                    ? open.stream().filter(m -> hasLiveScopedRevision(m, tally)).toList() : early;
            if (pool.size() != 1) {
                return Optional.empty();
            }
            Mechanism chosen = pool.get(0);
            String basis = early.isEmpty()
                    ? "the only mechanism of '" + mode + "' whose fields a live change record on the failing upstream's object touches"
                    : "its early-signal metric " + chosen.earlySignal() + " = "
                            + fmt(MechanismCatalog.observe(chosen.earlySignal(), this::series).total());
            inferred = chosen;
            for (String stat : sel.missingStats()) {
                caveats.add(new Missing("stats", stat + " is not collected (proxy stats): a caveat; "
                        + chosen.id() + " is inferred, not confirmed by its distinguishing metric"));
            }
            notes.add("mechanism " + chosen.id() + " is inferred: " + sel.missingStats() + " not collected (caveat, not a "
                    + "blocker); chosen from the flagged failure at the source reporter and " + basis);
            return Optional.of(chosen);
        }

        /** A flagged failure of the mode recorded at the source reporter: a log line, a client span or a flagged series. */
        private boolean flaggedAtSource(ModeTally tally) {
            boolean signal = tally.groups().stream().flatMap(g -> g.failing().stream())
                    .anyMatch(s -> s.flagged() && s.side() == FailureClassifier.Side.SOURCE);
            if (signal) {
                return true;
            }
            for (var hit : tally.series()) {
                for (var fs : cfg.flagSeries()) {
                    String reporter = fs.reporterLabel() == null ? null : hit.labels().get(fs.reporterLabel());
                    if (fs.name().equals(hit.name()) && reporter != null
                            && ("source".equalsIgnoreCase(reporter) || "client".equalsIgnoreCase(reporter))) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** True when some revision could be the live cause of this mechanism: field, kind, window, not superseded, scoped. */
        private boolean hasLiveScopedRevision(Mechanism m, ModeTally tally) {
            Set<String> scope = m.scope() == Scope.REPORTER ? tally.reporters() : tally.upstreams();
            for (ConfigRevision r : revisions) {
                Instant eff = effective(r);
                boolean inWindow = (from == null || !eff.isBefore(from)) && (now == null || !eff.isAfter(now));
                if (m.fieldMatches(r.field()) && m.kindMatches(r.objectKind()) && inWindow && superseder(r).isEmpty()
                        && scopedBy(r, scope) != null) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Stand-in evidence on the stats-fallback path only, and only for a kind the failure evidence lacks: log lines
         * whose JSON names the cause object, and the failure counters of the symptom service. Each says what it is.
         */
        private Evidence supplement(Evidence ev, ConfigRevision head) {
            var fb = cfg.statsFallback();
            List<EvidenceRef> m = new ArrayList<>(ev.metrics());
            List<EvidenceRef> l = new ArrayList<>(ev.logs());
            if (l.isEmpty()) {
                for (LogLine ln : logLines) {
                    if (ref(head).equals(Signals.firstJsonField(ln.message(), fb.objectKeys()))) {
                        l.add(new EvidenceRef(ln.id(), STAND_IN + "log line of " + ln.service() + " naming " + ref(head)
                                + " (about the object, not a failure line)", true));
                    }
                }
            }
            if (m.isEmpty() && symptom != null) {
                for (var ss : fb.symptomSeries()) {
                    for (var t : series(ss.name())) {
                        if (symptom.equals(t.labels().get(ss.label())) && t.value() > 0) {
                            m.add(new EvidenceRef(t.seriesId(), STAND_IN + "symptom counter " + t.name() + "{" + ss.label()
                                    + "=" + symptom + "} = " + fmt(t.value())
                                    + " (counts the failures; does not tell the mechanism)", true));
                        }
                    }
                }
            }
            return new Evidence(m, l, ev.spans());
        }

        // ------------------------------------------------------------------------------------------ shared stages

        private Map<String, Double> scores() {
            Map<String, Double> out = new LinkedHashMap<>();
            for (ModeTally t : cl.modes().values()) {
                if (t.groups().isEmpty() && t.series().isEmpty()) {
                    out.put(t.mode(), 0.0);
                    continue;
                }
                double dist = 0;
                for (Mechanism m : catalog.forMode(t.mode())) {
                    dist = Math.max(dist, MechanismCatalog.observe(m.distinguishingMetric(), this::series).total());
                }
                out.put(t.mode(), Math.max(Math.max(t.seriesTotal(), t.groups().size()), dist));
            }
            return out;
        }

        private List<ModeCount> counts() {
            Map<String, Double> s = scores();
            List<ModeCount> out = new ArrayList<>();
            for (ModeTally t : cl.modes().values()) {
                if (!t.groups().isEmpty() || !t.series().isEmpty()) {
                    out.add(new ModeCount(t.mode(), t.groups().size(), t.seriesTotal(), s.get(t.mode())));
                }
            }
            if (!cl.unclassified().isEmpty()) {
                out.add(new ModeCount("unclassified", cl.unclassified().size(), 0, 0));
            }
            return out;
        }

        /** Evidence for a mode: its flagged series and distinguishing metrics, its failing logs and spans. */
        private Evidence evidenceFor(ModeTally tally, Mechanism mech) {
            List<EvidenceRef> m = new ArrayList<>();
            if (mech != null) {
                for (var t : series(mech.distinguishingMetric())) {
                    if (t.value() > 0) {
                        m.add(new EvidenceRef(t.seriesId(), "distinguishing metric " + t.name() + " = " + fmt(t.value())));
                    }
                }
                for (var t : series(mech.earlySignal())) {
                    if (t.value() > 0) {
                        m.add(new EvidenceRef(t.seriesId(), "early signal " + t.name() + " = " + fmt(t.value())));
                    }
                }
            }
            for (var h : tally.series()) {
                if (m.stream().noneMatch(e -> e.id().equals(h.seriesId()))) {
                    m.add(new EvidenceRef(h.seriesId(), h.name() + "{flag=" + h.flag() + ", code=" + h.code() + "} = "
                            + fmt(h.value())));
                }
            }
            List<EvidenceRef> l = new ArrayList<>();
            List<EvidenceRef> s = new ArrayList<>();
            for (TraceGroup g : tally.groups()) {
                for (Signal sig : g.failing()) {
                    String what = (sig.kind().equals("span") ? sig.spanKind() + " span of " : "log line of ") + sig.service()
                            + (sig.status() == null ? "" : ", status " + sig.status())
                            + (sig.flagged() ? ", flag " + sig.flag() + (sig.flagDerived() ? " (derived from message)" : "") : "")
                            + (sig.upstream() == null ? "" : ", upstream " + sig.upstream());
                    (sig.kind().equals("span") ? s : l).add(new EvidenceRef(sig.id(), what));
                }
            }
            return new Evidence(m, l, s);
        }

        /** At least one metric, one log line and one span, or the claim is not made. */
        private List<Missing> gate(Evidence ev, String claim) {
            List<Missing> out = new ArrayList<>();
            if (ev.metrics().isEmpty()) {
                out.add(new Missing("metric", "a metric series supporting " + claim));
            }
            if (ev.logs().isEmpty()) {
                out.add(new Missing("log", "a log line supporting " + claim));
            }
            if (ev.spans().isEmpty()) {
                out.add(new Missing("span", "a trace span supporting " + claim));
            }
            return out;
        }

        /** Every other mechanism, with the observation that rules it out. */
        private void rulesOutOtherModes(String mode, Mechanism chosen) {
            int failing = cl.failingRecords();
            for (Mechanism m : catalog.all()) {
                if (m == chosen) {
                    continue;
                }
                ModeTally t = cl.modes().get(m.failureMode());
                boolean seen = t != null && (!t.groups().isEmpty() || !t.series().isEmpty());
                MechanismCatalog.Observed o = MechanismCatalog.observe(m.distinguishingMetric(), this::series);
                String metric = m.distinguishingMetric() == null ? "" : "; " + m.distinguishingMetric()
                        + (o.collected() ? " = " + fmt(o.total()) : " not collected");
                if (m.failureMode().equals(mode)) {
                    if (chosen != null) {
                        MechanismCatalog.Observed c = MechanismCatalog.observe(chosen.distinguishingMetric(), this::series);
                        String support = c.collected()
                                ? chosen.distinguishingMetric() + " = " + fmt(c.total()) + " supports " + chosen.id()
                                : "no live change record touches its fields on the failing upstream's object, while one "
                                        + "touches the fields of " + chosen.id();
                        ruledOut.add(new RuledOut(m.id(), "same failure mode, not supported: its distinguishing metric "
                                + m.distinguishingMetric() + (o.collected() ? " = " + fmt(o.total()) : " is not collected")
                                + ", while " + support, null));
                    }
                } else if (!seen) {
                    String flag = cfg.rule(m.failureMode()).map(AttributionConfig.FailureModeRule::flag).orElse("?");
                    ruledOut.add(new RuledOut(m.id(), "no " + flag + " flag among " + failing + " failing records" + metric,
                            null));
                }
            }
        }

        /** "The upstream is down": ruled out by a serving health metric and successful server spans. */
        private void rulesOutUpstreamDown(Set<String> scope) {
            for (String up : scope) {
                List<String> seen = new ArrayList<>();
                boolean down = false;
                for (var h : cfg.upstreamHealth()) {
                    for (var t : series(h.metric())) {
                        if (up.equals(t.labels().get(h.label()))) {
                            seen.add(t.name() + "{" + h.label() + "=" + up + "} = " + fmt(t.value()) + " [" + t.seriesId() + "]");
                            down |= t.value() <= 0;
                        }
                    }
                }
                List<String> ok = spans.stream().filter(s -> up.equals(s.service()) && "SERVER".equals(s.spanKind())
                        && "OK".equalsIgnoreCase(s.statusCode())).map(TraceSpan::id).toList();
                if (!ok.isEmpty()) {
                    seen.add("successful SERVER spans " + ok);
                }
                if (down) {
                    notes.add("health signals for " + up + " show it not serving: " + seen);
                } else if (!seen.isEmpty()) {
                    ruledOut.add(new RuledOut(up + " is down", "it is serving: " + String.join("; ", seen), null));
                }
            }
        }

        private Attribution declined(String mode, Mechanism mech, Evidence ev, List<Missing> missing, String question) {
            return declinedWith(mode, mech, ev, missing, question, List.of());
        }

        private Attribution declinedWith(String mode, Mechanism mech, Evidence ev, List<Missing> missing, String question,
                List<Correlated> correlated) {
            String summary = "declined: " + missing.stream().map(m -> m.kind() + " - " + m.what())
                    .collect(Collectors.joining("; "));
            return new Attribution(id, Attribution.DECLINED, Attribution.GENERATED, null, symptom, mode,
                    mode == null ? null : describe(mode), mech == null ? null : mechanismRef(mech), null, List.of(), null, ev,
                    List.copyOf(ruledOut), List.of(), correlated, List.copyOf(missing), question, summary, counts(), now, from,
                    List.copyOf(notes), List.copyOf(failing));
        }

        private MechanismRef mechanismRef(Mechanism m) {
            return new MechanismRef(m.id(), m.description(), metricRef(m.distinguishingMetric()), metricRef(m.earlySignal()));
        }

        private MetricRef metricRef(String name) {
            if (name == null) {
                return null;
            }
            List<Signals.SeriesTotal> s = series(name);
            if (s.isEmpty()) {
                return new MetricRef(name, List.of(), 0);
            }
            return new MetricRef(name, s.stream().map(Signals.SeriesTotal::seriesId).toList(),
                    s.stream().mapToDouble(Signals.SeriesTotal::value).sum());
        }

        private String describe(String mode) {
            return cfg.rule(mode).map(AttributionConfig.FailureModeRule::description).orElse(mode);
        }

        private Optional<ServiceInfo> service(String name) {
            if (name == null || ctx.services() == null) {
                return Optional.empty();
            }
            return ctx.services().stream().filter(s -> name.equals(s.id())).findFirst();
        }

        /** The service whose users see the failures: the edge rows' service, else the caller of failing calls. */
        private String symptomService() {
            String fromRows = majority(rows.stream().map(RequestObservation::service).toList());
            if (fromRows != null) {
                return fromRows;
            }
            return cl.signals().stream().filter(s -> s.failing() && s.side() == FailureClassifier.Side.SOURCE)
                    .map(Signal::service).filter(Objects::nonNull).findFirst()
                    .orElse(cl.signals().stream().filter(Signal::failing).map(Signal::service).filter(Objects::nonNull)
                            .findFirst().orElse(null));
        }
    }

    static Instant effective(ConfigRevision r) {
        return r.syncedAt() != null ? r.syncedAt() : r.mergedAt() != null ? r.mergedAt() : r.committedAt();
    }

    static String ref(ConfigRevision r) {
        return r.objectKind() + "/" + r.objectName();
    }

    static String majority(List<String> values) {
        Map<String, Integer> c = new LinkedHashMap<>();
        for (String v : values) {
            if (v != null) {
                c.merge(v, 1, Integer::sum);
            }
        }
        return c.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    static String fmt(double v) {
        return v == Math.rint(v) ? String.format(Locale.US, "%,d", (long) v) : String.format(Locale.US, "%,.2f", v);
    }
}
