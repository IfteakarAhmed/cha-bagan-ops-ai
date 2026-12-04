package com.chabagan.ops.app.agent;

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

    public RulesReasoner(ObjectMapper mapper, List<InjectionPattern> patterns) {
        this.mapper = mapper;
        this.patterns = patterns;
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

    private Reply reply(Map<String, Object> m) {
        try {
            return new Reply(mapper.writeValueAsString(m), "rules", 0);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
