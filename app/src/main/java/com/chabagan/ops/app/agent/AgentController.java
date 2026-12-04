package com.chabagan.ops.app.agent;

import com.chabagan.ops.app.api.ApiException;
import com.chabagan.ops.app.api.ErrorCode;
import com.chabagan.ops.app.api.Fields;
import com.chabagan.ops.app.api.RoleGuard;
import com.chabagan.ops.app.incident.IncidentLifecycle;
import com.chabagan.ops.app.incident.IncidentLifecycle.Step;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.core.incident.EventTypes;
import com.chabagan.ops.core.incident.Permission;
import com.chabagan.ops.core.observe.Clock;
import com.chabagan.ops.core.safety.Level;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The agent's API: status, a run on one incident, the kill switch, and a person's autonomy level. */
@RestController
public class AgentController {

    private final AgentService agent;
    private final AgentConfigService config;
    private final AgentRuntimeState runtime;
    private final ReasonerSelector reasoners;
    private final RoleGuard roles;
    private final IncidentLifecycle lifecycle;
    private final Clock clock;

    public AgentController(AgentService agent, AgentConfigService config, AgentRuntimeState runtime, ReasonerSelector reasoners,
            RoleGuard roles, IncidentLifecycle lifecycle, Clock clock) {
        this.agent = agent;
        this.config = config;
        this.runtime = runtime;
        this.reasoners = reasoners;
        this.roles = roles;
        this.lifecycle = lifecycle;
        this.clock = clock;
    }

    /** What is really in use. {@code rules} is a deterministic adapter and is never labelled a language model. */
    @GetMapping("/agent/status")
    public Map<String, Object> status() {
        var c = config.current();
        var s = reasoners.status();
        boolean kill = c.fileKillSwitch() || runtime.killSwitch();
        Map<String, Object> adapter = new LinkedHashMap<>();
        adapter.put("configured", s.configured());
        adapter.put("in_use", s.inUse());
        adapter.put("is_language_model", "llm".equals(s.inUse()));
        adapter.put("fallback_active", s.fallbackActive());
        adapter.put("fallback_reason", s.fallbackReason());
        if ("llm".equals(s.configured())) {
            adapter.put("model", c.llm().model());
            adapter.put("circuit_breaker", reasoners.breaker().snapshot());
            adapter.put("advisory_tasks", List.of("intent_assessment", "failure_mode_reading", "operator_narrative"));
        }
        adapter.put("description", switch (s.inUse()) {
            case "llm" -> "OpenAI-compatible language model (" + c.llm().model() + ")";
            case "fault" -> "fault adapter: replays recorded bad outputs (scenario R); not a real model";
            default -> "rules: deterministic, no language model, no network";
        });
        Map<String, Object> autonomy = new LinkedHashMap<>();
        autonomy.put("default", c.defaultLevel().name());
        autonomy.put("kill_switch", kill);
        autonomy.put("kill_switch_source", runtime.killSwitch() ? "operator" : c.fileKillSwitch() ? "config" : null);
        autonomy.put("effective_default", kill ? "L0" : c.defaultLevel().name());
        Map<String, Object> budgets = new LinkedHashMap<>();
        budgets.put("max_agent_steps", c.maxSteps());
        budgets.put("max_tool_calls", c.maxToolCalls());
        budgets.put("max_tokens", c.maxTokens());
        budgets.put("max_identical_plans", c.maxIdenticalPlans());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ready", true);
        out.put("adapter", adapter);
        out.put("autonomy", autonomy);
        out.put("budgets", budgets);
        out.put("guardrails", List.of("input", "output", "tool", "policy", "budget"));
        return out;
    }

    @PostMapping("/incidents/{id}/agent/run")
    public Map<String, Object> run(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor, @RequestHeader(name = "X-Role", required = false) String role) {
        return agent.run(id, body, Actor.of(actor, role));
    }

    @PostMapping("/agent/kill-switch")
    public Map<String, Object> killSwitch(@RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor, @RequestHeader(name = "X-Role", required = false) String role) {
        Fields f = Fields.of(body == null ? new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode() : body);
        boolean on = f.bool("on");
        String reason = f.string("reason");
        Actor who = roles.require(Actor.of(actor == null ? f.optString("actor") : actor, role), Permission.KILL_SWITCH);
        return runtime.setKillSwitch(on, reason, who);
    }

    @PutMapping("/incidents/{id}/autonomy")
    public Map<String, Object> autonomy(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor, @RequestHeader(name = "X-Role", required = false) String role) {
        Fields f = Fields.of(body == null ? new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode() : body);
        String levelText = f.string("level");
        Level level;
        try {
            level = Level.parse(levelText);
        } catch (IllegalArgumentException e) {
            throw Fields.invalid("'level' must be one of L0, L1, L2, L3", "level", "L0|L1|L2|L3");
        }
        String reason = f.string("reason");
        lifecycle.state(id);   // 404 for an unknown incident
        Actor who = roles.require(Actor.of(actor == null ? f.optString("actor") : actor, role), Permission.SET_AUTONOMY);
        Level before = agent.effectiveLevel(id);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("from", before.name());
        p.put("to", level.name());
        p.put("reason", reason);
        p.put("note", "autonomy " + before + " -> " + level + " set by " + who.actor() + ": " + reason);
        lifecycle.apply(id, who, clock.now(), List.of(Step.event(EventTypes.AUTONOMY_CHANGED, p)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident_id", id);
        out.put("autonomy", level.name());
        out.put("before", before.name());
        out.put("kill_switch", runtime.killSwitch());
        out.put("note", runtime.killSwitch() ? "The kill switch is on: the effective level stays L0 until it is turned off." : null);
        return out;
    }
}
