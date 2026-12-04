package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.AdminResetService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.core.incident.IncidentCommand;
import com.chabagan.ops.core.incident.Permission;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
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

    public IncidentCommandController(IncidentCommand commands, AdminResetService reset, RoleGuard roles, ObjectMapper mapper) {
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

    @PostMapping("/incidents/{id}/actions")
    public Map<String, Object> actions(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.execute(id, map(body), new IncidentCommand.Caller(actor, role));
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
}
