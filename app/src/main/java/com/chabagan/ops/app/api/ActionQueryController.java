package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.ActionOutcomes;
import com.chabagan.ops.app.incident.IncidentLifecycle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Where requested actions stand: queued, executing, executed (with before and after), failed, undone. Reads need no role. */
@RestController
public class ActionQueryController {

    private final ActionOutcomes outcomes;
    private final IncidentLifecycle lifecycle;

    public ActionQueryController(ActionOutcomes outcomes, IncidentLifecycle lifecycle) {
        this.outcomes = outcomes;
        this.lifecycle = lifecycle;
    }

    @GetMapping("/incidents/{id}/actions")
    public Map<String, Object> list(@PathVariable String id) {
        lifecycle.state(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident_id", id);
        out.put("actions", outcomes.list(id));
        return out;
    }

    @GetMapping("/incidents/{id}/actions/{actionId}")
    public Map<String, Object> one(@PathVariable String id, @PathVariable String actionId) {
        lifecycle.state(id);
        List<Map<String, Object>> all = outcomes.list(id);
        return all.stream().filter(a -> actionId.equals(a.get("action_id"))).findFirst().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>(a);
            m.put("incident_id", id);
            return m;
        }).orElseThrow(() -> new ApiException(ErrorCode.UNKNOWN_REFERENCE, "Action '" + actionId + "' has not been requested on " + id
                + "; no other action is substituted", Map.of("kind", "action", "action_id", actionId, "incident_id", id)));
    }
}
