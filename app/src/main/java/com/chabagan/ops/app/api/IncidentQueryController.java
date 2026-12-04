package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.IncidentQueryService;
import com.chabagan.ops.app.store.Actor;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reads of the incident view and its history. No role is needed: status and history stay readable. */
@RestController
public class IncidentQueryController {

    private final IncidentQueryService queries;

    public IncidentQueryController(IncidentQueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/incidents")
    public List<Map<String, Object>> list(@RequestParam(required = false) String severity,
            @RequestParam(required = false) String status, @RequestParam(required = false) String service) {
        return queries.list(severity, status, service);
    }

    @GetMapping("/incidents/{id}")
    public Map<String, Object> get(@PathVariable String id, @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return queries.detail(id, Actor.of(actor, role));
    }

    @GetMapping("/incidents/{id}/timeline")
    public Map<String, Object> timeline(@PathVariable String id) {
        return queries.timeline(id);
    }

    @GetMapping("/history/{entityId}")
    public Map<String, Object> history(@PathVariable String entityId) {
        return queries.history(entityId);
    }
}
