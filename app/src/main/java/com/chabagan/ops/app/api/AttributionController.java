package com.chabagan.ops.app.api;

import com.chabagan.ops.app.attribution.AttributionService;
import com.chabagan.ops.app.store.Actor;
import com.chabagan.ops.app.store.DatasetInfo;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** R2: compute the attribution of a stored dataset; confirm, correct or decline it on the incident. */
@RestController
public class AttributionController {

    private final ScenarioResolver resolver;
    private final AttributionService attribution;

    public AttributionController(ScenarioResolver resolver, AttributionService attribution) {
        this.resolver = resolver;
        this.attribution = attribution;
    }

    @GetMapping("/scenarios/{datasetId}/attribution")
    public AttributionService.View compute(@PathVariable String datasetId,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        DatasetInfo d = resolver.resolve(datasetId);
        return attribution.attribute(d, Actor.of(actor, role));
    }

    @PostMapping("/incidents/{id}/attribution")
    public Map<String, Object> review(@PathVariable String id, @RequestBody(required = false) JsonNode body,
            @RequestHeader(name = "X-Actor", required = false) String actor,
            @RequestHeader(name = "X-Role", required = false) String role) {
        return attribution.review(id, body, Actor.of(actor, role));
    }
}
