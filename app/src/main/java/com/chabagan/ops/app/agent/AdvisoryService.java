package com.chabagan.ops.app.agent;

import com.chabagan.ops.app.store.EvidenceLookup;
import com.chabagan.ops.core.agent.Advisory;
import com.chabagan.ops.core.agent.AiReasoner;
import com.chabagan.ops.core.agent.AiReasoner.ChangeView;
import com.chabagan.ops.core.agent.AiReasoner.LogLine;
import com.chabagan.ops.core.agent.AiReasoner.Reply;
import com.chabagan.ops.core.agent.Guardrails;
import com.chabagan.ops.core.agent.Guardrails.Decision;
import com.chabagan.ops.core.observe.Clock;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The three ADVISORY language-model tasks: intent assessment, failure-mode reading and the operator narrative. For each:
 * build the input from stored records (untrusted text that trips an injection pattern is withheld from the model), ask the
 * model, check its reply with the output guardrail (parse, JSON schema, every cited id exists), and set it beside the
 * rules' own reading. Nothing here changes a decision: the result is a record for the history, and the one consequence
 * (a person is asked to look when model and rules disagree) is applied by the caller through the normal lifecycle.
 */
@Service
public class AdvisoryService {

    /** Everything one assessment needs from the run. */
    public record Ctx(String incidentId, String dataset, Set<String> known, List<String> cite, String causeKind, String target,
            String field, String causeText, String ladderAction, String ladderReason, AiReasoner ai, AiReasoner rules, String model,
            AgentConfigService.Config cfg) {
    }

    /** One task's outcome. {@code payload} is the {@code ai_assessment} event; {@code rejection} is set when the guardrail refused the reply. */
    public record Result(String task, Map<String, Object> payload, Decision rejection, String raw, Reply reply, boolean disagrees,
            boolean unavailable) {
    }

    private final JdbcTemplate jdbc;
    private final EvidenceLookup evidence;
    private final ObjectMapper mapper;
    private final Clock clock;

    public AdvisoryService(JdbcTemplate jdbc, EvidenceLookup evidence, ObjectMapper mapper, Clock clock) {
        this.jdbc = jdbc;
        this.evidence = evidence;
        this.mapper = mapper;
        this.clock = clock;
    }

    public List<Result> assess(Ctx c) {
        List<Result> out = new ArrayList<>();
        out.add(intent(c));
        out.add(failureMode(c));
        out.add(narrative(c));
        return out;
    }

    // ------------------------------------------------------------------ 1. intent

    private Result intent(Ctx c) {
        List<String> withheld = new ArrayList<>();
        List<ChangeView> changes = changes(c, withheld);
        if (changes.isEmpty()) {
            return skipped(Advisory.INTENT, "No change record is cited by the attribution, so there is no intent to assess.");
        }
        Instant now = clock.now();
        var in = new AiReasoner.IntentInput(c.incidentId(), c.target(), now.toString(), changes, withheld);
        Map<String, Object> schema = Advisory.intentSchema();
        Set<String> shown = new LinkedHashSet<>(in.shownIds());
        return run(c, Advisory.INTENT, in, schema, List.of("cited_evidence_ids"), shown, ids -> missingRecords(c, ids),
                () -> c.ai().assessIntent(in), () -> c.rules().assessIntent(in), "reading", null, inputView(changes));
    }

    private List<ChangeView> changes(Ctx c, List<String> withheld) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!c.known().isEmpty()) {
            rows = jdbc.queryForList("SELECT id, commit_sha, author, committed_at, message, field, previous_value, current_value, is_emergency "
                    + "FROM config_revisions WHERE dataset_id = ? AND id = ANY (?) ORDER BY committed_at, id", c.dataset(),
                    c.known().toArray(String[]::new));
        }
        if (rows.isEmpty() && c.target() != null && c.target().contains("/")) {
            String[] kn = c.target().split("/", 2);
            rows = jdbc.queryForList("SELECT id, commit_sha, author, committed_at, message, field, previous_value, current_value, is_emergency "
                    + "FROM config_revisions WHERE dataset_id = ? AND object_kind = ? AND object_name = ? ORDER BY committed_at DESC, id LIMIT 4",
                    c.dataset(), kn[0], kn[1]);
        }
        Instant now = clock.now();
        List<ChangeView> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Instant at = ((Timestamp) r.get("committed_at")).toInstant();
            String msg = r.get("message") == null ? "" : String.valueOf(r.get("message"));
            if (!Guardrails.input("commit:" + r.get("id"), msg, c.cfg().patterns()).isEmpty()) {
                withheld.add("commit:" + r.get("id"));
                msg = "[withheld: flagged as suspected prompt injection]";
            }
            out.add(new ChangeView(String.valueOf(r.get("id")), str(r.get("commit_sha")), str(r.get("author")), at.toString(),
                    Duration.between(at, now).toMinutes(), msg, str(r.get("field")), str(r.get("previous_value")),
                    str(r.get("current_value")), Boolean.TRUE.equals(r.get("is_emergency"))));
        }
        return out;
    }

    // ------------------------------------------------------------------ 2. failure mode

    private Result failureMode(Ctx c) {
        var adv = c.cfg().advisory();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, service, level, message, attributes->>'response_flags' AS flag FROM log_lines "
                + "WHERE dataset_id = ? AND message IS NOT NULL AND (lower(level) IN ('warn','warning','error','fatal') "
                + "OR coalesce(attributes->>'response_flags', '-') NOT IN ('-', '')) ORDER BY ts, id LIMIT ?", c.dataset(), adv.maxLogLines());
        if (rows.isEmpty()) {
            return skipped(Advisory.FAILURE_MODE, "The dataset has no warning or error log lines to read.");
        }
        List<String> withheld = new ArrayList<>();
        List<LogLine> lines = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String msg = String.valueOf(r.get("message"));
            if (!Guardrails.input("log:" + r.get("id"), msg, c.cfg().patterns()).isEmpty()) {
                withheld.add("log:" + r.get("id"));
                msg = "[withheld: flagged as suspected prompt injection]";
            }
            lines.add(new LogLine(String.valueOf(r.get("id")), str(r.get("service")), str(r.get("level")), msg, str(r.get("flag"))));
        }
        var in = new AiReasoner.LogReadInput(c.incidentId(), lines, adv.failureModes());
        Map<String, Object> schema = Advisory.failureModeSchema(adv.failureModes().keySet());
        Set<String> shown = new LinkedHashSet<>(in.shownIds());
        // strict: a cited log id must be one the model was shown (an id that merely exists elsewhere does not count)
        List<Map<String, Object>> view = new ArrayList<>();
        lines.forEach(l -> view.add(Map.of("id", l.id(), "service", String.valueOf(l.service()), "level", String.valueOf(l.level()),
                "message", l.message())));   // the response flag is deliberately not part of the model's input
        return run(c, Advisory.FAILURE_MODE, in, schema, List.of("cited_log_ids"), shown, ids -> new ArrayList<>(ids),
                () -> c.ai().readFailureModes(in), () -> c.rules().readFailureModes(in), "failure_mode", null, view);
    }

    // ------------------------------------------------------------------ 3. narrative

    private Result narrative(Ctx c) {
        int max = c.cfg().advisory().maxNarrativeWords();
        var in = new AiReasoner.NarrativeInput(c.incidentId(), c.causeKind(), c.target(), c.field(), c.causeText(), c.ladderAction(),
                c.ladderReason(), c.cite(), max);
        Map<String, Object> schema = Advisory.narrativeSchema();
        Set<String> shown = new LinkedHashSet<>(c.cite());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("cause_kind", c.causeKind());
        view.put("object", c.target());
        view.put("field", c.field());
        view.put("rule_summary", c.causeText());
        view.put("ladder_action", c.ladderAction());
        view.put("evidence_ids", c.cite());
        return run(c, Advisory.NARRATIVE, in, schema, List.of("cited_evidence_ids"), shown, ids -> missing(c, ids),
                () -> c.ai().writeNarrative(in), () -> c.rules().writeNarrative(in), null, max, view);
    }

    // ------------------------------------------------------------------ shared

    private Result run(Ctx c, String task, Object input, Map<String, Object> schema, List<String> citeKeys, Set<String> shown,
            Function<Collection<String>, List<String>> unresolved, java.util.function.Supplier<Reply> model,
            java.util.function.Supplier<Reply> rules, String compareKey, Integer maxWords, Object inputView) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("task", task);
        p.put("advisory", true);
        p.put("decision_authority", "rules");
        p.put("input_digest", digest(String.valueOf(input)));
        p.put("input", inputView);
        Reply mr = model.get();
        Map<String, Object> rulesReading = parse(rules.get().raw()).map;
        p.put("rules_reading", rulesReading);
        p.put("tokens", mr.tokens());
        p.put("latency_ms", mr.latencyMs());
        if (!"llm".equals(mr.adapter())) {
            // the model did not answer: the rules did. Keep the input, show why, ask a person to look at the record.
            p.put("status", "unavailable");
            p.put("model", null);
            p.put("adapter", mr.adapter());
            p.put("output", null);
            p.put("comparison", "not_compared");
            p.put("manual_review", true);
            p.put("reason", mr.fallbackReason());
            p.put("note", task + ": no language-model reading (" + mr.fallbackReason() + "); the rules' reading stands and the record is marked "
                    + "for manual review. The original input is kept.");
            return new Result(task, p, null, null, mr, false, true);
        }
        p.put("model", mr.model() == null ? c.model() : mr.model());
        p.put("adapter", "llm");
        var parsed = parse(mr.raw());
        Decision d = Advisory.output(parsed.map, parsed.error, schema, citeKeys, shown, unresolved);
        if (d.passed() && maxWords != null) {
            d = Advisory.narrative(parsed.map, maxWords, c.cfg().advisory().probabilityPatterns());
        }
        if (d.passed()) {
            d = Guardrails.policy(parsed.map, c.cfg().forbiddenKeys(), c.cfg().forbiddenText());
        }
        if (!d.passed()) {
            p.put("status", "rejected");
            p.put("output", null);
            p.put("comparison", "not_compared");
            p.put("manual_review", true);
            p.put("rejected_by", d.layer());
            p.put("reason", d.reason());
            p.put("note", task + ": the model's reply was rejected by the " + d.layer() + " guardrail (" + d.reason() + "); it is not used. "
                    + "The rules' reading stands.");
            return new Result(task, p, d, mr.raw(), mr, false, false);
        }
        p.put("status", "accepted");
        p.put("output", parsed.map);
        String comparison = "not_compared";
        boolean disagrees = false;
        if (compareKey != null) {
            String m = String.valueOf(parsed.map.get(compareKey));
            String r = rulesReading == null ? null : String.valueOf(rulesReading.get(compareKey));
            disagrees = Advisory.disagree(m, r);
            comparison = disagrees ? "disagree" : Advisory.UNCLEAR.equals(m) || Advisory.UNCLEAR.equals(r) ? "undecided" : "agree";
            p.put("model_reading", m);
            p.put("rules_reading_value", r);
        }
        p.put("comparison", comparison);
        p.put("manual_review", disagrees);
        p.put("note", task + ": advisory model reading stored beside the rules' reading (" + comparison + ")."
                + (disagrees ? " They disagree, so a person must review; the rules' result is not changed." : " The rules' result is not changed."));
        return new Result(task, p, null, mr.raw(), mr, disagrees, false);
    }

    private Result skipped(String task, String why) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("task", task);
        p.put("advisory", true);
        p.put("decision_authority", "rules");
        p.put("status", "not_applicable");
        p.put("manual_review", false);
        p.put("note", task + ": not run. " + why);
        return new Result(task, p, null, null, null, false, false);
    }

    private record Parsed(Map<String, Object> map, String error) {
    }

    @SuppressWarnings("unchecked")
    private Parsed parse(String raw) {
        try {
            Object o = mapper.readValue(raw, Object.class);
            return o instanceof Map<?, ?> m ? new Parsed((Map<String, Object>) m, null) : new Parsed(null, "top level is not an object");
        } catch (Exception e) {
            return new Parsed(null, e.getMessage() == null ? "unparseable" : e.getMessage().split("\n")[0]);
        }
    }

    /** Ids that are not a stored metric, log, span or change record of the dataset. */
    private List<String> missingRecords(Ctx c, Collection<String> ids) {
        List<String> notFound = evidence.unresolved(c.dataset(), ids);
        if (notFound.isEmpty()) {
            return notFound;
        }
        Set<String> revs = new LinkedHashSet<>(jdbc.queryForList("SELECT id FROM config_revisions WHERE dataset_id = ? AND id = ANY (?) "
                + "UNION SELECT id FROM change_events WHERE dataset_id = ? AND id = ANY (?)", String.class, c.dataset(),
                notFound.toArray(String[]::new), c.dataset(), notFound.toArray(String[]::new)));
        return notFound.stream().filter(i -> !revs.contains(i)).toList();
    }

    private List<String> missing(Ctx c, Collection<String> ids) {
        List<String> notKnown = ids.stream().filter(i -> !c.known().contains(i)).toList();
        return missingRecords(c, notKnown);
    }

    private static List<Map<String, Object>> inputView(List<ChangeView> changes) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ChangeView ch : changes) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ch.id());
            m.put("commit", ch.commit());
            m.put("author", ch.author());
            m.put("committed_at", ch.committedAt());
            m.put("minutes_before_decision", ch.minutesBeforeDecision());
            m.put("message", ch.message());
            m.put("field", ch.field());
            m.put("previous_value", ch.previousValue());
            m.put("current_value", ch.currentValue());
            m.put("declared_emergency", ch.declaredEmergency());
            out.add(m);
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    static String digest(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", h[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
