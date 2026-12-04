package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.AdminResetService;
import com.chabagan.ops.app.incident.IncidentCommandService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.core.incident.Permission;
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

    private final IncidentCommandService commands;
    private final AdminResetService reset;
    private final RoleGuard roles;

    public IncidentCommandController(IncidentCommandService commands, AdminResetService reset, RoleGuard roles) {
        this.commands = commands;
        this.reset = reset;
        this.roles = roles;
    }

    @PostMapping("/incidents/{id}/plans")
    public Map<String, Object> plans(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.propose(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/approvals")
    public Map<String, Object> approvals(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.decide(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/actions")
    public Map<String, Object> actions(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.execute(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/verification")
    public Map<String, Object> verification(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.verify(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/closure")
    public Map<String, Object> closure(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.close(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/escalation")
    public Map<String, Object> escalation(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.escalate(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/resume")
    public Map<String, Object> resume(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.resume(id, body, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return commands.reopen(id, body, Actor.of(actor, role));
    }

    @PostMapping("/admin/reset")
    public Map<String, Object> reset(@RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        roles.require(Actor.of(actor, role), Permission.RESET);
        return reset.reset();
    }
}
