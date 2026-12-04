package com.chabagan.ops.core.attribution;

import com.chabagan.ops.core.attribution.AttributionConfig.FailureModeRule;
import com.chabagan.ops.core.attribution.AttributionConfig.FlagSeries;
import com.chabagan.ops.core.attribution.AttributionConfig.Reporter;
import com.chabagan.ops.core.observe.LogLine;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.TraceSpan;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Classifies failure evidence by response flag x reporter x status, using the table in the configuration. A trace is
 * read as one unit: a flag anywhere in it decides its mode, and unflagged parent spans only carry the error upward.
 * No flag at both the source and the destination is a genuine upstream error. Flagged metric series are classified
 * the same way and weighted by their value.
 */
public final class FailureClassifier {

    /** Which side of a call recorded the signal. */
    public enum Side {
        SOURCE, DESTINATION, UNKNOWN
    }

    /** One log line or span reduced to what classification needs. */
    public record Signal(String kind, String id, String traceId, String spanId, String parentSpanId, String service,
            String spanKind, Side side, String flag, boolean flagDerived, Integer status, boolean failing,
            String upstream, String pod, String reason, Instant at) {

        public boolean flagged() {
            return flag != null && !flag.isBlank() && !"-".equals(flag);
        }
    }

    /** All signals of one trace (or one trace-less log line) and the mode they show. */
    public record TraceGroup(String key, String mode, String underlyingMode, List<Signal> signals) {

        public List<Signal> failing() {
            return signals.stream().filter(Signal::failing).toList();
        }
    }

    /** A flagged series and the mode its flag maps to. */
    public record SeriesHit(String seriesId, String name, Map<String, String> labels, double value, String flag,
            Integer code, String upstream, String reporterWorkload) {
    }

    /** What was seen for one failure mode. */
    public record ModeTally(String mode, List<TraceGroup> groups, List<SeriesHit> series) {

        public double seriesTotal() {
            return series.stream().mapToDouble(SeriesHit::value).sum();
        }

        /** Upstreams the evidence names: client-side upstream fields, failing servers under a client, series labels. */
        public Set<String> upstreams() {
            Set<String> out = new LinkedHashSet<>();
            for (TraceGroup g : groups) {
                Set<String> clientSpans = new LinkedHashSet<>();
                for (Signal s : g.signals()) {
                    if (s.upstream() != null) {
                        out.add(s.upstream());
                    }
                    if ("CLIENT".equals(s.spanKind()) && s.spanId() != null) {
                        clientSpans.add(s.spanId());
                    }
                }
                for (Signal s : g.failing()) {
                    if ("SERVER".equals(s.spanKind()) && s.parentSpanId() != null && clientSpans.contains(s.parentSpanId())
                            && !s.flagged()) {
                        out.add(s.service());
                    }
                }
            }
            series.stream().map(SeriesHit::upstream).filter(java.util.Objects::nonNull).forEach(out::add);
            return out;
        }

        /** Workloads that recorded the flagged failures. */
        public Set<String> reporters() {
            Set<String> out = new LinkedHashSet<>();
            for (TraceGroup g : groups) {
                for (Signal s : g.failing()) {
                    if (s.flagged() && s.service() != null) {
                        out.add(s.service());
                    }
                }
            }
            series.stream().map(SeriesHit::reporterWorkload).filter(java.util.Objects::nonNull).forEach(out::add);
            return out;
        }

        /** Services that called the upstream: the sources of the failing calls. */
        public Set<String> callers() {
            Set<String> out = new LinkedHashSet<>();
            for (TraceGroup g : groups) {
                for (Signal s : g.failing()) {
                    if (s.side() == Side.SOURCE && s.service() != null) {
                        out.add(s.service());
                    }
                }
            }
            return out;
        }
    }

    /** The classification of one dataset. {@code modes} keeps the table order. */
    public record Classification(Map<String, ModeTally> modes, List<TraceGroup> unclassified, List<Signal> signals) {

        public int failingRecords() {
            return (int) signals.stream().filter(Signal::failing).count();
        }
    }

    private final AttributionConfig cfg;

    public FailureClassifier(AttributionConfig cfg) {
        this.cfg = cfg;
    }

    public Classification classify(List<LogLine> logs, List<TraceSpan> spans, List<MetricSample> flagSamples) {
        List<Signal> signals = new ArrayList<>();
        logs.forEach(l -> signals.add(fromLog(l)));
        spans.forEach(s -> signals.add(fromSpan(s)));

        Map<String, List<Signal>> byTrace = new LinkedHashMap<>();
        for (Signal s : signals) {
            String key = s.traceId() != null && !s.traceId().isBlank() ? "trace:" + s.traceId() : s.kind() + ":" + s.id();
            byTrace.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }

        Map<String, ModeTally> modes = new LinkedHashMap<>();
        for (FailureModeRule r : cfg.failureModes()) {
            modes.putIfAbsent(r.mode(), new ModeTally(r.mode(), new ArrayList<>(), new ArrayList<>()));
        }
        List<TraceGroup> unclassified = new ArrayList<>();
        for (Map.Entry<String, List<Signal>> e : byTrace.entrySet()) {
            List<Signal> group = e.getValue();
            if (group.stream().noneMatch(Signal::failing)) {
                continue;
            }
            TraceGroup g = classifyGroup(e.getKey(), group);
            if (g.mode() == null) {
                unclassified.add(g);
            } else {
                modes.get(g.mode()).groups().add(g);
            }
        }

        for (FlagSeries fs : cfg.flagSeries()) {
            for (Signals.SeriesTotal t : Signals.totals(flagSamples.stream().filter(m -> m.name().equals(fs.name())).toList())) {
                String flag = t.labels().get(fs.flagLabel());
                Integer code = Signals.intOrNull(t.labels().get(fs.codeLabel()));
                Side side = side(t.labels().get(fs.reporterLabel()));
                if (flag == null || "-".equals(flag) || t.value() <= 0) {
                    continue;
                }
                Optional<FailureModeRule> rule = flaggedRule(flag, side, code);
                if (rule.isPresent()) {
                    modes.get(rule.get().mode()).series().add(new SeriesHit(t.seriesId(), t.name(), t.labels(), t.value(),
                            flag, code, Signals.host(t.labels().get(fs.destinationLabel())), t.labels().get(fs.sourceLabel())));
                }
            }
        }
        return new Classification(modes, unclassified, signals);
    }

    private TraceGroup classifyGroup(String key, List<Signal> group) {
        List<Signal> failing = group.stream().filter(Signal::failing).toList();
        for (FailureModeRule r : cfg.failureModes()) {
            if (r.noFlag()) {
                continue;
            }
            for (Signal s : failing) {
                if (s.flagged() && r.flag().equalsIgnoreCase(s.flag()) && sideMatches(r.reporter(), s.side())
                        && r.statusMatches(s.status())) {
                    String underlying = r.amplifier() ? underlying(failing) : null;
                    return new TraceGroup(key, r.mode(), underlying, group);
                }
            }
        }
        String noFlag = noFlagMode(failing);
        return new TraceGroup(key, noFlag, null, group);
    }

    /** The no-flag mode the destination side of an amplified trace shows, if any. */
    private String underlying(List<Signal> failing) {
        for (FailureModeRule r : cfg.failureModes()) {
            if (!r.noFlag()) {
                continue;
            }
            boolean dest = failing.stream().anyMatch(s -> !s.flagged() && s.side() == Side.DESTINATION && r.statusMatches(s.status()));
            if (dest) {
                return r.mode();
            }
        }
        return null;
    }

    private String noFlagMode(List<Signal> failing) {
        List<Signal> plain = failing.stream().filter(s -> !s.flagged()).toList();
        for (FailureModeRule r : cfg.failureModes()) {
            if (!r.noFlag()) {
                continue;
            }
            boolean src = plain.stream().anyMatch(s -> s.side() == Side.SOURCE && r.statusMatches(s.status()));
            boolean dst = plain.stream().anyMatch(s -> s.side() == Side.DESTINATION && r.statusMatches(s.status()));
            boolean any = plain.stream().anyMatch(s -> s.side() != Side.UNKNOWN && r.statusMatches(s.status()));
            boolean ok = switch (r.reporter()) {
                case BOTH -> src && dst;
                case SOURCE -> src;
                case DESTINATION -> dst;
                case ANY -> any;
            };
            if (ok) {
                return r.mode();
            }
        }
        return null;
    }

    private Optional<FailureModeRule> flaggedRule(String flag, Side side, Integer code) {
        return cfg.failureModes().stream().filter(r -> !r.noFlag() && r.flag().equalsIgnoreCase(flag)
                && sideMatches(r.reporter(), side) && r.statusMatches(code)).findFirst();
    }

    private static boolean sideMatches(Reporter r, Side side) {
        return switch (r) {
            case ANY, BOTH -> true;
            case SOURCE -> side == Side.SOURCE;
            case DESTINATION -> side == Side.DESTINATION;
        };
    }

    private static Side side(String reporter) {
        if (reporter == null) {
            return Side.UNKNOWN;
        }
        return switch (reporter.trim().toLowerCase(Locale.ROOT)) {
            case "source", "client" -> Side.SOURCE;
            case "destination", "server" -> Side.DESTINATION;
            default -> Side.UNKNOWN;
        };
    }

    Signal fromLog(LogLine l) {
        Map<String, String> a = l.attributes() == null ? Map.of() : l.attributes();
        String flag = a.get("response_flags");
        boolean derived = false;
        if (flag == null || flag.isBlank()) {
            flag = null;
            for (AttributionConfig.MessageHint h : cfg.logMessageHints()) {
                if (l.message() != null && l.message().contains(h.contains())) {
                    flag = h.flag();
                    derived = true;
                    break;
                }
            }
        }
        var keys = cfg.logMessageKeys();
        Integer status = Signals.intOrNull(Signals.firstJsonField(l.message(), keys.status()));
        String upstream = Signals.host(a.get("upstream_cluster"));
        if (upstream == null) {
            upstream = Signals.host(Signals.firstJsonField(l.message(), keys.upstream()));
        }
        String pod = a.get("pod");
        if (pod == null) {
            pod = Signals.firstJsonField(l.message(), keys.pod());
        }
        String level = l.level() == null ? "" : l.level().toLowerCase(Locale.ROOT);
        boolean hasFlag = flag != null && !"-".equals(flag);
        boolean failing = hasFlag || cfg.failureLogLevels().contains(level)
                || (status != null && (status >= 500 || status == 429));
        return new Signal("log", l.id(), l.traceId(), null, null, l.service(), null, side(a.get("reporter")), flag, derived,
                status, failing, hasFlag ? upstream : (failing ? upstream : null), pod,
                Signals.firstJsonField(l.message(), keys.reason()), l.timestamp());
    }

    Signal fromSpan(TraceSpan s) {
        Map<String, Object> a = s.attributes() == null ? Map.of() : s.attributes();
        Object f = a.get("response_flags");
        String flag = f == null ? null : f.toString();
        Integer status = Signals.intOrNull(a.get("http.response.status_code"));
        boolean failing = "ERROR".equalsIgnoreCase(s.statusCode()) || (status != null && status >= 400);
        Side side = switch (s.spanKind() == null ? "" : s.spanKind().toUpperCase(Locale.ROOT)) {
            case "CLIENT" -> Side.SOURCE;
            case "SERVER" -> Side.DESTINATION;
            default -> Side.UNKNOWN;
        };
        String upstream = null;
        if (side == Side.SOURCE) {
            for (String k : cfg.spanUpstreamKeys()) {
                Object v = a.get(k);
                if (v != null && Signals.host(v.toString()) != null) {
                    upstream = Signals.host(v.toString());
                    break;
                }
            }
        }
        String pod = null;
        for (String k : cfg.pod().attributeKeys()) {
            Object v = a.get(k);
            if (v != null) {
                pod = v.toString();
                break;
            }
        }
        return new Signal("span", s.id(), s.traceId(), s.spanId(), s.parentSpanId(), s.service(), s.spanKind(), side, flag,
                false, status, failing, upstream, pod, null, null);
    }
}
