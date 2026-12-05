package com.chabagan.ops.app.ingest;

import com.chabagan.ops.app.ingest.acl.AttributeAliases;
import com.chabagan.ops.app.ingest.acl.Dedup;
import com.chabagan.ops.app.ingest.acl.Timestamps;
import com.chabagan.ops.app.ingest.directory.Directory;
import com.chabagan.ops.core.observe.ChangeEvent;
import com.chabagan.ops.core.observe.ConfigRevision;
import com.chabagan.ops.core.observe.LogLine;
import com.chabagan.ops.core.observe.MetricKind;
import com.chabagan.ops.core.observe.MetricSample;
import com.chabagan.ops.core.observe.RequestObservation;
import com.chabagan.ops.core.observe.ScenarioContext;
import com.chabagan.ops.core.observe.ServiceInfo;
import com.chabagan.ops.core.observe.TraceSpan;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/**
 * Anti-corruption layer for fixture files. Turns the Part I compact form and the Part II counter/OTLP form into
 * core records: derived ids, offsets to UTC instants, canonical attribute names, deduplication by natural key and
 * flags for unknown services and objects. Sections are read by presence, never by scenario letter or file name.
 * Log messages, commit messages and span attributes are stored verbatim as untrusted data.
 */
@Component
public class FixtureDecoder {

    /** Label names that carry a service id. Workload and pod names are not service ids. */
    private static final Set<String> SERVICE_LABELS = Set.of("service", "destination_service");
    private static final String[] SPAN_KINDS = {"UNSPECIFIED", "INTERNAL", "SERVER", "CLIENT", "PRODUCER", "CONSUMER"};
    private static final String[] SPAN_STATUS = {"UNSET", "OK", "ERROR"};

    /** Top-level keys that make a file a telemetry fixture. */
    public static final Set<String> SECTIONS = Set.of("request_observations", "metric_series", "log_lines",
            "trace_spans", "config_revisions", "counters", "otlp", "change_events");

    public static final String UNKNOWN_SERVICE = "unknown_service";
    public static final String UNKNOWN_OBJECT = "unknown_object";

    /** Everything decoded from one file, ready to store. */
    public record Decoded(
            String format,
            ScenarioContext context,
            String directorySource,
            String directoryFingerprint,
            List<RequestObservation> requests,
            List<MetricSample> samples,
            List<LogLine> logs,
            List<TraceSpan> spans,
            List<ConfigRevision> revisions,
            List<ChangeEvent> changes,
            Map<String, Integer> counts,
            Map<String, Integer> duplicatesDropped,
            Map<String, Integer> flagCounts,
            List<String> unknownServices) {
    }

    private final ObjectMapper mapper;
    private final ObjectMapper canonical;

    public FixtureDecoder(ObjectMapper mapper) {
        this.mapper = mapper;
        this.canonical = mapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    // ------------------------------------------------------------------ directory

    /** The fixture's own service list when it has one, else the configured directory. */
    public Directory effectiveDirectory(JsonNode root, Directory configured) {
        JsonNode services = root.path("context").path("services");
        if (!services.isArray() || services.isEmpty()) {
            return configured;
        }
        List<ServiceInfo> list = new ArrayList<>();
        for (JsonNode s : services) {
            String id = text(s.get("id"));
            if (id == null) {
                throw new FixtureException("context.services entries need an id");
            }
            list.add(new ServiceInfo(id, text(s.get("name")), text(s.get("owner")),
                    s.hasNonNull("edge_path") ? s.get("edge_path").asBoolean() : null, true));
        }
        return configured.withServices(list);
    }

    public String directorySource(JsonNode root) {
        JsonNode services = root.path("context").path("services");
        return services.isArray() && !services.isEmpty() ? "fixture" : "config";
    }

    // ------------------------------------------------------------------ decode

    public Decoded decode(String datasetId, String path, JsonNode root, Directory dir) {
        if (!root.isObject()) {
            throw new FixtureException("a fixture must be a JSON object");
        }
        boolean compact = root.has("request_observations") || root.has("metric_series") || root.has("log_lines")
                || root.has("trace_spans") || root.has("config_revisions");
        boolean advanced = root.has("counters") || root.has("otlp") || root.has("change_events");
        if (!compact && !advanced) {
            throw new FixtureException("not a telemetry fixture: expected request_observations, metric_series, "
                    + "log_lines, trace_spans, config_revisions, counters, otlp or change_events");
        }
        String format = compact && advanced ? "mixed" : compact ? "compact" : "advanced";

        JsonNode window = root.path("window");
        Instant windowStart = window.hasNonNull("start") ? time(window.get("start"), "window.start") : null;
        Instant windowEnd = window.hasNonNull("end") ? time(window.get("end"), "window.end") : null;
        Integer step = window.hasNonNull("step_seconds") ? window.get("step_seconds").asInt() : null;

        JsonNode ctx = root.path("context");
        Instant decision = ctx.hasNonNull("decision_time") ? time(ctx.get("decision_time"), "context.decision_time") : null;

        Map<String, Integer> dropped = new LinkedHashMap<>();

        List<RequestObservation> requests = decodeRequests(root.get("request_observations"), windowStart, dir);

        List<MetricSample> samples = new ArrayList<>();
        decodeWindowSeries(root.get("metric_series"), samples, dir);
        decodeCounters(root.get("counters"), windowStart, step, samples, dir);
        Dedup.Result<MetricSample> samplesU = Dedup.unique(samples, FixtureDecoder::sampleKey);
        dropped.put("metric_samples", samplesU.dropped());
        requireUniqueSeriesIds(samplesU.kept());

        List<LogLine> logs = new ArrayList<>();
        decodeCompactLogs(root.get("log_lines"), logs, dir);
        decodeOtlpLogs(root.path("otlp").get("logs"), logs, dir);
        Dedup.Result<LogLine> logsU = Dedup.unique(logs, l -> String.join("|", s(l.service()), l.timestamp().toString(),
                s(l.traceId()), l.attributes().getOrDefault("request_id", ""), s(l.message())));
        dropped.put("log_lines", logsU.dropped());
        requireUniqueIds("log_lines", logsU.kept(), LogLine::id);

        List<TraceSpan> spans = new ArrayList<>();
        decodeCompactSpans(root.get("trace_spans"), spans, dir);
        decodeOtlpSpans(root.path("otlp").get("traces"), spans, dir);
        Dedup.Result<TraceSpan> spansU = Dedup.unique(spans, sp -> sp.traceId() + "|" + sp.spanId());
        dropped.put("trace_spans", spansU.dropped());
        requireUniqueIds("trace_spans", spansU.kept(), TraceSpan::id);

        List<ConfigRevision> revisions = decodeRevisions(root.get("config_revisions"), dir);
        revisions.addAll(deriveRevisions(root.get("change_events"), dir, revisions));
        Dedup.Result<ConfigRevision> revU = Dedup.unique(revisions, r -> String.join("|", s(r.repository()), r.path(),
                s(r.field()), s(r.commitSha()), s(r.objectKind()), s(r.objectName())));
        dropped.put("config_revisions", revU.dropped());
        requireUniqueIds("config_revisions", revU.kept(), ConfigRevision::id);

        Dedup.Result<ChangeEvent> chgU = Dedup.unique(decodeChanges(root.get("change_events"), dir),
                c -> c.source() + "|" + c.at() + "|" + json(c.detail()));
        dropped.put("change_events", chgU.dropped());
        requireUniqueIds("change_events", chgU.kept(), ChangeEvent::id);

        Set<String> seriesIds = new LinkedHashSet<>();
        Map<String, Integer> flagCounts = new TreeMap<>();
        Set<String> unknownServices = new TreeSet<>();
        List<MetricSample> keptSamples = samplesU.kept();
        for (MetricSample m : keptSamples) {
            if (seriesIds.add(m.seriesId())) {
                countFlags(m.flags(), flagCounts, unknownServices);
            }
        }
        requests.forEach(r -> countFlags(r.flags(), flagCounts, unknownServices));
        logsU.kept().forEach(l -> countFlags(l.flags(), flagCounts, unknownServices));
        spansU.kept().forEach(sp -> countFlags(sp.flags(), flagCounts, unknownServices));
        revU.kept().forEach(r -> countFlags(r.flags(), flagCounts, unknownServices));
        chgU.kept().forEach(c -> countFlags(c.flags(), flagCounts, unknownServices));

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("request_observations", requests.size());
        counts.put("metric_series", seriesIds.size());
        counts.put("metric_samples", keptSamples.size());
        counts.put("log_lines", logsU.kept().size());
        counts.put("trace_spans", spansU.kept().size());
        counts.put("config_revisions", revU.kept().size());
        counts.put("change_events", chgU.kept().size());

        ScenarioContext context = new ScenarioContext(datasetId, path, text(root.get("scenario")),
                text(root.get("title")), text(root.get("reading")), windowStart, windowEnd, step, decision,
                dir.services(), plainList(ctx.get("edge_path")), text(ctx.get("declared_emergency_pattern")),
                facts(ctx, root));

        return new Decoded(format, context, directorySource(root), dir.fingerprint(), requests, keptSamples,
                logsU.kept(), spansU.kept(), revU.kept(), chgU.kept(), counts, dropped, flagCounts,
                List.copyOf(unknownServices));
    }

    // ------------------------------------------------------------------ request observations

    private List<RequestObservation> decodeRequests(JsonNode node, Instant windowStart, Directory dir) {
        List<RequestObservation> out = new ArrayList<>();
        if (node == null || node.isNull()) {
            return out;
        }
        JsonNode columns = node.path("columns");
        JsonNode rows = node.path("rows");
        if (!columns.isArray() || !rows.isArray()) {
            throw new FixtureException("request_observations needs 'columns' and 'rows' arrays");
        }
        Map<String, Integer> idx = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            idx.put(columns.get(i).asText(), i);
        }
        int n = 0;
        for (JsonNode row : rows) {
            n++;
            if (!row.isArray()) {
                throw new FixtureException("request_observations row " + n + " is not an array");
            }
            Set<String> flags = flags();
            String id = cell(row, idx, "id") != null ? cell(row, idx, "id").asText() : String.format("REQ-%05d", n);
            JsonNode t = cell(row, idx, "timestamp");
            Instant ts;
            if (t == null) {
                throw new FixtureException("request row " + n + " has no timestamp");
            } else if (t.isNumber()) {
                if (windowStart == null) {
                    throw new FixtureException("request timestamps are offsets and need window.start");
                }
                ts = windowStart.plusMillis(Math.round(t.asDouble() * 1000));
            } else {
                ts = time(t, "request row " + n + " timestamp", flags);
            }
            String service = text(cell(row, idx, "service"));
            flagService(dir, service, flags);
            out.add(new RequestObservation(id, ts, text(cell(row, idx, "route")), service,
                    text(cell(row, idx, "outcome")), intOr(cell(row, idx, "attempt_number"), 1),
                    bool(cell(row, idx, "is_canary")), bool(cell(row, idx, "mesh_rejected")),
                    longOr(cell(row, idx, "latency_ms"), 0), flags));
        }
        requireUniqueIds("request_observations", out, RequestObservation::id);
        return out;
    }

    private static JsonNode cell(JsonNode row, Map<String, Integer> idx, String col) {
        Integer i = idx.get(col);
        if (i == null || i >= row.size() || row.get(i).isNull()) {
            return null;
        }
        return row.get(i);
    }

    // ------------------------------------------------------------------ metrics

    private void decodeWindowSeries(JsonNode node, List<MetricSample> out, Directory dir) {
        if (node == null || !node.isArray()) {
            return;
        }
        for (JsonNode m : node) {
            String name = requiredText(m, "name", "metric_series");
            Map<String, String> labels = labels(m.get("labels"));
            Instant ws = time(m.get("window_start"), "metric_series.window_start");
            Instant we = time(m.get("window_end"), "metric_series.window_end");
            String id = text(m.get("id")) != null ? text(m.get("id")) : seriesId(name, labels);
            Double value = m.hasNonNull("value") ? m.get("value").asDouble() : null;
            out.add(new MetricSample(id, name, labels, MetricKind.WINDOW_TOTAL, ws, we, value,
                    seriesFlags(labels, dir)));
        }
    }

    private void decodeCounters(JsonNode node, Instant windowStart, Integer step, List<MetricSample> out, Directory dir) {
        if (node == null || !node.isArray()) {
            return;
        }
        if (windowStart == null || step == null) {
            throw new FixtureException("counters need window.start and window.step_seconds");
        }
        for (JsonNode c : node) {
            String name = requiredText(c, "name", "counters");
            Map<String, String> labels = labels(c.get("labels"));
            MetricKind kind = "gauge".equals(text(c.get("type"))) ? MetricKind.GAUGE : MetricKind.COUNTER;
            String id = seriesId(name, labels);
            Set<String> flags = seriesFlags(labels, dir);
            JsonNode values = c.path("values");
            for (int i = 0; i < values.size(); i++) {
                Instant at = windowStart.plusSeconds((long) i * step);
                JsonNode v = values.get(i);
                // null is a scrape gap: kept as a gap, never filled in
                out.add(new MetricSample(id, name, labels, kind, at, at, v.isNull() ? null : v.asDouble(), flags));
            }
        }
    }

    private Set<String> seriesFlags(Map<String, String> labels, Directory dir) {
        Set<String> flags = flags();
        for (String l : SERVICE_LABELS) {
            flagService(dir, labels.get(l), flags);
        }
        return flags;
    }

    private static String sampleKey(MetricSample m) {
        return m.name() + new TreeMap<>(m.labels()) + "|" + m.windowStart() + "|" + m.windowEnd();
    }

    private static void requireUniqueSeriesIds(List<MetricSample> kept) {
        Map<String, String> byId = new LinkedHashMap<>();
        for (MetricSample m : kept) {
            String ident = m.name() + new TreeMap<>(m.labels());
            String prev = byId.putIfAbsent(m.seriesId(), ident);
            if (prev != null && !prev.equals(ident)) {
                throw new FixtureException("metric series id " + m.seriesId() + " is used by two different series");
            }
        }
    }

    // ------------------------------------------------------------------ logs

    private void decodeCompactLogs(JsonNode node, List<LogLine> out, Directory dir) {
        if (node == null || !node.isArray()) {
            return;
        }
        Set<String> known = Set.of("id", "timestamp", "service", "level", "message", "trace_id");
        for (JsonNode l : node) {
            Set<String> flags = flags();
            Instant ts = time(l.get("timestamp"), "log_lines.timestamp", flags);
            String service = text(l.get("service"));
            flagService(dir, service, flags);
            Map<String, String> attrs = new LinkedHashMap<>();
            l.fields().forEachRemaining(e -> {
                if (!known.contains(e.getKey()) && !e.getValue().isNull()) {
                    attrs.put(e.getKey(), asString(e.getValue()));
                }
            });
            String message = text(l.get("message"));
            String traceId = text(l.get("trace_id"));
            String id = text(l.get("id")) != null ? text(l.get("id"))
                    : "LOG-" + hash(String.join("|", s(service), ts.toString(), s(traceId), s(message))).substring(0, 12);
            out.add(new LogLine(id, ts, service, lower(text(l.get("level"))), message, traceId, attrs, flags));
        }
    }

    private void decodeOtlpLogs(JsonNode node, List<LogLine> out, Directory dir) {
        if (node == null || !node.path("resourceLogs").isArray()) {
            return;
        }
        for (JsonNode rl : node.get("resourceLogs")) {
            Map<String, Object> resource = otlpAttrs(rl.path("resource").get("attributes"));
            for (JsonNode sl : rl.path("scopeLogs")) {
                for (JsonNode rec : sl.path("logRecords")) {
                    Set<String> flags = flags();
                    Instant ts = Timestamps.fromUnixNano(rec.path("timeUnixNano").asText(null));
                    if (ts == null) {
                        throw new FixtureException("an OTLP log record has no valid timeUnixNano");
                    }
                    Map<String, Object> attrs = AttributeAliases.normalise(otlpAttrs(rec.get("attributes")));
                    Object svc = resource.getOrDefault("service.name", attrs.get("service.name"));
                    String service = svc == null ? null : svc.toString();
                    flagService(dir, service, flags);
                    Map<String, String> sattrs = new LinkedHashMap<>();
                    attrs.forEach((k, v) -> sattrs.put(k, String.valueOf(v)));
                    String message = rec.path("body").isMissingNode() ? null : String.valueOf(anyValue(rec.get("body")));
                    String traceId = emptyToNull(text(rec.get("traceId")));
                    String id = "LOG-" + hash(String.join("|", s(service), ts.toString(), s(traceId), s(message))).substring(0, 12);
                    out.add(new LogLine(id, ts, service, lower(text(rec.get("severityText"))), message, traceId, sattrs, flags));
                }
            }
        }
    }

    // ------------------------------------------------------------------ spans

    private void decodeCompactSpans(JsonNode node, List<TraceSpan> out, Directory dir) {
        if (node == null || !node.isArray()) {
            return;
        }
        for (JsonNode sp : node) {
            Set<String> flags = flags();
            String traceId = requiredText(sp, "trace_id", "trace_spans");
            String spanId = requiredText(sp, "span_id", "trace_spans");
            String service = text(sp.get("service"));
            flagService(dir, service, flags);
            Map<String, Object> attrs = new LinkedHashMap<>();
            sp.path("attributes").fields().forEachRemaining(e -> attrs.put(e.getKey(), plain(e.getValue())));
            String id = text(sp.get("id")) != null ? text(sp.get("id")) : traceId + ":" + spanId;
            out.add(new TraceSpan(id, traceId, spanId, emptyToNull(text(sp.get("parent_span_id"))), service,
                    text(sp.get("span_kind")), text(sp.get("status_code")), text(sp.get("name")), null, null,
                    AttributeAliases.normalise(attrs), flags));
        }
    }

    private void decodeOtlpSpans(JsonNode node, List<TraceSpan> out, Directory dir) {
        if (node == null || !node.path("resourceSpans").isArray()) {
            return;
        }
        for (JsonNode rs : node.get("resourceSpans")) {
            Map<String, Object> resource = otlpAttrs(rs.path("resource").get("attributes"));
            Object svc = resource.get("service.name");
            String service = svc == null ? null : svc.toString();
            for (JsonNode ss : rs.path("scopeSpans")) {
                for (JsonNode sp : ss.path("spans")) {
                    Set<String> flags = flags();
                    flagService(dir, service, flags);
                    String traceId = requiredText(sp, "traceId", "OTLP span");
                    String spanId = requiredText(sp, "spanId", "OTLP span");
                    int kind = sp.path("kind").asInt(0);
                    int status = sp.path("status").path("code").asInt(0);
                    out.add(new TraceSpan(traceId + ":" + spanId, traceId, spanId,
                            emptyToNull(text(sp.get("parentSpanId"))), service,
                            SPAN_KINDS[kind >= 0 && kind < SPAN_KINDS.length ? kind : 0], SPAN_STATUS[status >= 0 && status < 3 ? status : 0],
                            text(sp.get("name")), Timestamps.fromUnixNano(sp.path("startTimeUnixNano").asText(null)),
                            Timestamps.fromUnixNano(sp.path("endTimeUnixNano").asText(null)),
                            AttributeAliases.normalise(otlpAttrs(sp.get("attributes"))), flags));
                }
            }
        }
    }

    // ------------------------------------------------------------------ revisions and change events

    private List<ConfigRevision> decodeRevisions(JsonNode node, Directory dir) {
        List<ConfigRevision> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode r : node) {
            Set<String> flags = flags();
            String repo = text(r.get("repository"));
            String path = requiredText(r, "path", "config_revisions");
            String kind = text(r.get("object_kind"));
            String name = text(r.get("object_name"));
            if (!dir.knowsObject(repo, path, kind, name)) {
                flags.add(UNKNOWN_OBJECT + ":" + s(kind) + "/" + s(name) + "@" + path);
            }
            Instant committed = time(r.get("committed_at"), "config_revisions.committed_at", flags);
            String commit = text(r.get("commit_sha"));
            String field = text(r.get("field"));
            String id = text(r.get("id")) != null ? text(r.get("id"))
                    : "CFG-" + hash(String.join("|", s(repo), path, s(field), s(commit))).substring(0, 12);
            out.add(new ConfigRevision(id, repo, path, kind, name, field, text(r.get("previous_value")),
                    text(r.get("current_value")), commit, text(r.get("author")), committed,
                    optTime(r, "merged_at", flags), optTime(r, "synced_at", flags), text(r.get("message")),
                    r.path("is_emergency").asBoolean(false), flags));
        }
        return out;
    }

    /** Flag on a revision that was not in the fixture's own config_revisions but read from a git change event. */
    public static final String DERIVED_FROM_CHANGE_EVENT = "derived_from_change_event";

    /**
     * Advanced fixtures carry no config_revisions: the same fact arrives as a {@code git} change event with the object
     * path, the field and the before and after values. Each such event that names a LISTED object (exact path, never the
     * nearest one) and carries a field, a commit and both values becomes a revision record, flagged
     * {@code derived_from_change_event:CHG-...}. The change event itself is kept unchanged and is still the source; this only
     * lets the attribution, the safety gate and the simulated cluster read the change the way they read a Part I revision.
     * A revision the fixture already declares (same repository, path, field, commit) is not derived again. The commit message
     * is carried over as data: it is untrusted text and is never read as an instruction.
     */
    private List<ConfigRevision> deriveRevisions(JsonNode node, Directory dir, List<ConfigRevision> declared) {
        List<ConfigRevision> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        Set<String> have = new LinkedHashSet<>();
        declared.forEach(r -> have.add(String.join("|", s(r.repository()), r.path(), s(r.field()), s(r.commitSha()))));
        for (JsonNode e : node) {
            if (!"git".equals(text(e.get("source"))) || !e.hasNonNull("path") || !e.hasNonNull("field")
                    || !e.hasNonNull("current") || !e.hasNonNull("previous")) {
                continue;
            }
            String repo = text(e.hasNonNull("repo") ? e.get("repo") : e.get("repository"));
            String path = text(e.get("path"));
            String sha = text(e.hasNonNull("sha") ? e.get("sha") : e.get("commit_sha"));
            var obj = dir.objectAt(repo, path);
            if (obj.isEmpty() || sha == null || !have.add(String.join("|", s(obj.get().repository()), path, text(e.get("field")), sha))) {
                continue;
            }
            Set<String> flags = flags();
            Instant at = time(e.get("at"), "change_events.at", flags);
            String field = text(e.get("field"));
            Map<String, Object> detail = new TreeMap<>();
            e.fields().forEachRemaining(f -> {
                if (!f.getKey().equals("source") && !f.getKey().equals("at")) {
                    detail.put(f.getKey(), plain(f.getValue()));
                }
            });
            String chg = "CHG-" + hash("git|" + at + "|" + json(detail)).substring(0, 12);
            flags.add(DERIVED_FROM_CHANGE_EVENT + ":" + chg);
            out.add(new ConfigRevision("CFG-" + hash(String.join("|", s(obj.get().repository()), path, s(field), s(sha))).substring(0, 12),
                    obj.get().repository(), path, obj.get().kind(), obj.get().name(), field, text(e.get("previous")),
                    text(e.get("current")), sha, text(e.get("author")), at, null, syncedAt(node, sha), text(e.get("message")),
                    e.path("is_emergency").asBoolean(false), flags));
        }
        return out;
    }

    /** When a gitops event names this commit as the synced revision and succeeded, that is when it took effect in the cluster. */
    private Instant syncedAt(JsonNode events, String sha) {
        Instant best = null;
        for (JsonNode g : events) {
            if ("gitops".equals(text(g.get("source"))) && sha.equals(text(g.get("revision")))
                    && "Succeeded".equalsIgnoreCase(text(g.get("result")))) {
                Instant t = time(g.get("at"), "change_events.at", flags());
                if (t != null && (best == null || t.isBefore(best))) {
                    best = t;
                }
            }
        }
        return best;
    }

    private List<ChangeEvent> decodeChanges(JsonNode node, Directory dir) {
        List<ChangeEvent> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode e : node) {
            Set<String> flags = flags();
            String source = requiredText(e, "source", "change_events");
            Instant at = time(e.get("at"), "change_events.at", flags);
            String repo = text(e.hasNonNull("repo") ? e.get("repo") : e.get("repository"));
            String path = text(e.get("path"));
            Map<String, Object> detail = new TreeMap<>();
            e.fields().forEachRemaining(f -> {
                if (!f.getKey().equals("source") && !f.getKey().equals("at")) {
                    detail.put(f.getKey(), plain(f.getValue()));
                }
            });
            if (path != null && !dir.knowsObject(repo, path, null, null)) {
                flags.add(UNKNOWN_OBJECT + ":" + s(repo) + ":" + path);
            }
            String id = "CHG-" + hash(source + "|" + at + "|" + json(detail)).substring(0, 12);
            out.add(new ChangeEvent(id, source, at, repo, path, detail, flags));
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> facts(JsonNode ctx, JsonNode root) {
        Set<String> structured = Set.of("services", "edge_path", "declared_emergency_pattern", "decision_time");
        Map<String, Object> facts = new LinkedHashMap<>();
        ctx.fields().forEachRemaining(f -> {
            if (!structured.contains(f.getKey())) {
                facts.put(f.getKey(), plain(f.getValue()));
            }
        });
        // The fixture's own explanatory notes (Section 17 corrections): kept so they can be quoted, labelled as the fixture's.
        if (root.get("corrections") != null && root.get("corrections").isArray() && !facts.containsKey("fixture_notes")) {
            facts.put("fixture_notes", plainList(root.get("corrections")));
        }
        return facts;
    }

    private List<Object> plainList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        return mapper.convertValue(node, new TypeReference<List<Object>>() {
        });
    }

    private void flagService(Directory dir, String service, Set<String> flags) {
        if (service != null && !service.isBlank() && !dir.knowsService(service)) {
            flags.add(UNKNOWN_SERVICE + ":" + service);
        }
    }

    private static void countFlags(Set<String> flags, Map<String, Integer> counts, Set<String> unknownServices) {
        for (String f : flags) {
            int c = f.indexOf(':');
            counts.merge(c < 0 ? f : f.substring(0, c), 1, Integer::sum);
            if (f.startsWith(UNKNOWN_SERVICE + ":")) {
                unknownServices.add(f.substring(UNKNOWN_SERVICE.length() + 1));
            }
        }
    }

    private static <T> void requireUniqueIds(String kind, List<T> items, java.util.function.Function<T, String> id) {
        Set<String> seen = new LinkedHashSet<>();
        for (T item : items) {
            if (!seen.add(id.apply(item))) {
                throw new FixtureException(kind + ": id " + id.apply(item)
                        + " is used by two different records");
            }
        }
    }

    private static Set<String> flags() {
        return new TreeSet<>();
    }

    private Instant time(JsonNode n, String what) {
        return time(n, what, null);
    }

    /** Parses a timestamp to UTC; an offset-less one is flagged ambiguous; an unparseable one rejects the file. */
    private Instant time(JsonNode n, String what, Set<String> flags) {
        Timestamps.Parsed p = n == null || n.isNull() ? null : Timestamps.parse(n.asText());
        if (p == null) {
            throw new FixtureException(what + " is missing or not an ISO-8601 timestamp");
        }
        if (p.ambiguous() && flags != null) {
            flags.add(Timestamps.AMBIGUOUS_FLAG);
        }
        return p.instant();
    }

    private Instant optTime(JsonNode parent, String field, Set<String> flags) {
        return parent.hasNonNull(field) ? time(parent.get(field), field, flags) : null;
    }

    private Map<String, String> labels(JsonNode n) {
        Map<String, String> out = new TreeMap<>();
        if (n != null && n.isObject()) {
            n.fields().forEachRemaining(e -> out.put(e.getKey(), asString(e.getValue())));
        }
        return out;
    }

    private Map<String, Object> otlpAttrs(JsonNode list) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (list != null && list.isArray()) {
            for (JsonNode kv : list) {
                String key = text(kv.get("key"));
                if (key != null) {
                    out.put(key, anyValue(kv.get("value")));
                }
            }
        }
        return out;
    }

    private Object anyValue(JsonNode v) {
        if (v == null || v.isNull()) {
            return null;
        }
        if (v.has("stringValue")) {
            return v.get("stringValue").asText();
        }
        if (v.has("intValue")) {
            String t = v.get("intValue").asText();
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                return t;
            }
        }
        if (v.has("doubleValue")) {
            return v.get("doubleValue").asDouble();
        }
        if (v.has("boolValue")) {
            return v.get("boolValue").asBoolean();
        }
        if (v.has("arrayValue")) {
            List<Object> l = new ArrayList<>();
            v.path("arrayValue").path("values").forEach(x -> l.add(anyValue(x)));
            return l;
        }
        if (v.has("kvlistValue")) {
            return otlpAttrs(v.path("kvlistValue").get("values"));
        }
        if (v.has("bytesValue")) {
            return v.get("bytesValue").asText();
        }
        return null;
    }

    private Object plain(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        if (n.isTextual()) {
            return n.asText();
        }
        if (n.isIntegralNumber()) {
            return n.canConvertToLong() ? (Object) n.asLong() : n.bigIntegerValue();
        }
        if (n.isFloatingPointNumber()) {
            return n.asDouble();
        }
        if (n.isBoolean()) {
            return n.asBoolean();
        }
        return mapper.convertValue(n, Object.class);
    }

    private static String asString(JsonNode n) {
        return n.isTextual() ? n.asText() : n.toString();
    }

    private static String text(JsonNode n) {
        return n == null || n.isNull() || n.isMissingNode() ? null : n.asText();
    }

    private static String requiredText(JsonNode n, String field, String where) {
        String t = text(n.get(field));
        if (t == null) {
            throw new FixtureException(where + " entry is missing '" + field + "'");
        }
        return t;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(java.util.Locale.ROOT);
    }

    private static String s(String v) {
        return v == null ? "" : v;
    }

    private static int intOr(JsonNode n, int dflt) {
        return n == null ? dflt : n.asInt(dflt);
    }

    private static long longOr(JsonNode n, long dflt) {
        return n == null ? dflt : n.asLong(dflt);
    }

    private static boolean bool(JsonNode n) {
        return n != null && n.asBoolean(false);
    }

    private String json(Object o) {
        try {
            return canonical.writeValueAsString(o);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new FixtureException("cannot serialise " + o.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static String seriesId(String name, Map<String, String> labels) {
        return "MS-" + hash(name + new TreeMap<>(labels)).substring(0, 12);
    }

    static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
