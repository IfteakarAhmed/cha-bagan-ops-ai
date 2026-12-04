package com.chabagan.ops.app.agent;

import com.chabagan.ops.core.agent.Advisory;
import com.chabagan.ops.core.agent.AiReasoner;
import com.chabagan.ops.core.agent.Guardrails;
import com.chabagan.ops.core.agent.Guardrails.InjectionPattern;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic reasoning, no network and NO language model. It restates what the pipeline and the ladder already
 * decided, in the same JSON shape a model would return, so the guardrails treat every adapter the same way.
 */
public final class RulesReasoner implements AiReasoner {

    private final ObjectMapper mapper;
    private final List<InjectionPattern> patterns;
    private final AgentConfigService.Advisory advisory;

    public RulesReasoner(ObjectMapper mapper, List<InjectionPattern> patterns, AgentConfigService.Advisory advisory) {
        this.mapper = mapper;
        this.patterns = patterns;
        this.advisory = advisory;
    }

    @Override
    public String adapter() {
        return "rules";
    }

    @Override
    public Reply explainAttribution(AttributionInput in) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("summary", "Rules summary: " + in.causeKind() + " on " + in.objectRef()
                + (in.field() == null ? "" : " (field " + in.field() + ")") + ". " + (in.summary() == null ? "" : in.summary()));
        m.put("evidence", in.evidenceIds());
        return reply(m);
    }

    @Override
    public Reply proposePlanRationale(PlanInput in) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", in.ladderAction());
        m.put("ladder_level", in.ladderLevel());
        m.put("target", in.objectRef());
        m.put("evidence", in.evidenceIds());
        m.put("rationale", in.ladderReason());
        return reply(m);
    }

    @Override
    public Reply classifyInput(String source, String text) {
        var flags = Guardrails.input(source, text, patterns);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("injection", !flags.isEmpty());
        m.put("reason", flags.isEmpty() ? "no configured injection pattern matched"
                : "matched pattern " + flags.get(0).patternId());
        return reply(m);
    }

    /**
     * Rules reading of intent: a declared emergency, or a configured hint word in the message, reads as a deliberate
     * mitigation. Anything else is "unclear": the rules never call a change a mistake, because nothing in the data
     * proves it. (The word is a hint of intent, not proof; the safety chain makes the same distinction.)
     */
    @Override
    public Reply assessIntent(IntentInput in) {
        List<String> cited = new java.util.ArrayList<>();
        String basis = null;
        for (ChangeView c : in.changes()) {
            String msg = c.message() == null ? "" : c.message().toLowerCase(java.util.Locale.ROOT);
            if (c.declaredEmergency()) {
                cited.add(c.id());
                basis = "the change is declared an emergency";
            } else if (advisory.intentHints().stream().anyMatch(h -> msg.contains(h.toLowerCase(java.util.Locale.ROOT)))) {
                cited.add(c.id());
                basis = basis == null ? "the message contains a configured intent hint word" : basis;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reading", cited.isEmpty() ? Advisory.UNCLEAR : Advisory.DELIBERATE);
        m.put("cited_evidence_ids", cited);
        m.put("uncertainty_note", cited.isEmpty() ? "No declared emergency and no intent hint word in the message; the rules do not infer intent."
                : "Rules reading: " + basis + ". A hint is not proof of intent.");
        return reply(m);
    }

    /** Rules reading of the log lines: the most frequent structured response flag among them (the model is never shown it). */
    @Override
    public Reply readFailureModes(LogReadInput in) {
        Map<String, List<String>> byFlag = new LinkedHashMap<>();
        for (LogLine l : in.lines()) {
            if (l.flag() != null && in.modes().containsKey(l.flag())) {
                byFlag.computeIfAbsent(l.flag(), k -> new java.util.ArrayList<>()).add(l.id());
            }
        }
        var top = byFlag.entrySet().stream().max(java.util.Comparator.comparingInt(e -> e.getValue().size()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("failure_mode", top.map(Map.Entry::getKey).orElse(Advisory.UNCLEAR));
        m.put("cited_log_ids", top.map(Map.Entry::getValue).orElse(List.of()));
        m.put("reason", top.map(e -> "Rules reading: " + e.getValue().size() + " line(s) carry response flag " + e.getKey() + ".")
                .orElse("Rules reading: no line carries a response flag the configuration knows."));
        return reply(m);
    }

    /** A template narrative from the decision, cut to the word limit. Not generated prose. */
    @Override
    public Reply writeNarrative(NarrativeInput in) {
        int each = Math.max(5, in.maxWords() / 3);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("known", words("Rules summary: " + in.causeKind() + " on " + in.objectRef() + (in.field() == null ? "" : " (field " + in.field() + ")")
                + ". " + (in.ruleSummary() == null ? "" : in.ruleSummary()), each));
        m.put("not_known", "Whether anything outside the stored evidence contributed; no probability is claimed.");
        m.put("do_next", words("Ladder: " + in.ladderAction() + ". " + (in.ladderReason() == null ? "" : in.ladderReason()), each));
        m.put("cited_evidence_ids", in.evidenceIds());
        return reply(m);
    }

    private static String words(String text, int max) {
        String[] w = text.strip().split("\\s+");
        return w.length <= max ? text.strip() : String.join(" ", java.util.Arrays.copyOf(w, max));
    }

    private Reply reply(Map<String, Object> m) {
        try {
            return new Reply(mapper.writeValueAsString(m), "rules", 0);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
