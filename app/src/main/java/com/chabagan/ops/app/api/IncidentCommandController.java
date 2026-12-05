package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.AdminResetService;
import com.chabagan.ops.app.incident.DatasetSwitchService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.core.incident.IncidentCommand;
import com.chabagan.ops.core.incident.Permission;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The lifecycle commands and the admin reset. Roles come from X-Role (id or display name). */
@RestController
public class IncidentCommandController {

    private final IncidentCommand commands;
    private final ObjectMapper mapper;
    private final AdminResetService reset;
    private final RoleGuard roles;
    private final DatasetSwitchService datasets;
    private final ScenarioController scenarios;

    public IncidentCommandController(IncidentCommand commands, AdminResetService reset, RoleGuard roles, ObjectMapper mapper,
            DatasetSwitchService datasets, ScenarioController scenarios) {
        this.datasets = datasets;
        this.scenarios = scenarios;
        this.commands = commands;
        this.mapper = mapper;
        this.reset = reset;
        this.roles = roles;
    }

    @PostMapping("/incidents/{id}/plans")
    public Map<String, Object> plans(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.propose(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    @PostMapping("/incidents/{id}/approvals")
    public Map<String, Object> approvals(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.decide(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    /** 202 when the action was accepted and queued for the worker; 200 for a replay of a key already accepted. */
    @PostMapping("/incidents/{id}/actions")
    public ResponseEntity<Map<String, Object>> actions(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return accepted(commands.execute(id, map(body), new IncidentCommand.Caller(actor, role)));
    }

    @PostMapping("/incidents/{id}/actions/{actionId}/undo")
    public ResponseEntity<Map<String, Object>> undo(@PathVariable String id, @PathVariable String actionId,
            @RequestBody(required = false) JsonNode body, @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return accepted(commands.undo(id, actionId, map(body), new IncidentCommand.Caller(actor, role)));
    }

    private static ResponseEntity<Map<String, Object>> accepted(Map<String, Object> out) {
        return ResponseEntity.status(Boolean.TRUE.equals(out.get("replayed")) ? HttpStatus.OK : HttpStatus.ACCEPTED).body(out);
    }

    @PostMapping("/incidents/{id}/verification")
    public Map<String, Object> verification(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.verify(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    @PostMapping("/incidents/{id}/closure")
    public Map<String, Object> closure(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.close(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    @PostMapping("/incidents/{id}/escalation")
    public Map<String, Object> escalation(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.escalate(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    @PostMapping("/incidents/{id}/resume")
    public Map<String, Object> resume(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.resume(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    @PostMapping("/incidents/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.reopen(id, map(body), new IncidentCommand.Caller(actor, role));
    }

    /** A JSON object as a map; anything else is null, which the command rejects as "the body must be a JSON object". */
    @SuppressWarnings("unchecked")
    private Map<String, Object> map(JsonNode body) {
        return body != null && body.isObject() ? mapper.convertValue(body, Map.class) : null;
    }

    @PostMapping("/admin/reset")
    public Map<String, Object> reset(@RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        roles.require(Actor.of(actor, role), Permission.RESET);
        return reset.reset();
    }

    /** Loads a judge-supplied dataset folder at runtime. Same permission as /admin/reset. */
    @PostMapping("/admin/dataset")
    public Map<String, Object> dataset(@RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role, @RequestBody(required = false) JsonNode body) {
        roles.require(Actor.of(actor, role), Permission.RESET);
        JsonNode p = body == null ? null : body.get("path");
        if (p == null || !p.isTextual()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_input", "Field 'path' is required and must be text",
                    Map.of("field", "path"));
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>(datasets.load(p.asText()));
        out.put("scenarios", scenarios.scenarios().get("scenarios"));
        return out;
    }
}
