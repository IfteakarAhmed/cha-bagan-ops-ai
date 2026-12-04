package com.chabagan.ops.app.api;

import com.chabagan.ops.app.attribution.AttributionService;
import com.chabagan.ops.app.impact.ImpactService;
import com.chabagan.ops.app.impact.IncidentSeverityService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.chabagan.ops.core.impact.Impact;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** R3: the impact of a dataset's failures (pure read) and the severity change of an incident. */
@RestController
public class IncidentController {

    private final ScenarioResolver resolver;
    private final AttributionService attribution;
    private final ImpactService impacts;
    private final IncidentSeverityService severities;

    public IncidentController(ScenarioResolver resolver, AttributionService attribution, ImpactService impacts,
            IncidentSeverityService severities) {
        this.resolver = resolver;
        this.attribution = attribution;
        this.impacts = impacts;
        this.severities = severities;
    }

    /** Blast radius, error rates, retry amplification and the severity the policy computes. Records nothing. */
    @GetMapping("/scenarios/{datasetId}/impact")
    public Impact impact(@PathVariable String datasetId, @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        DatasetInfo d = resolver.resolve(datasetId);
        return impacts.assess(d, attribution.compute(d), Actor.of(actor, role));
    }

    @PatchMapping("/incidents/{id}")
    public Map<String, Object> patch(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return severities.patch(id, body, Actor.of(actor, role));
    }
}
