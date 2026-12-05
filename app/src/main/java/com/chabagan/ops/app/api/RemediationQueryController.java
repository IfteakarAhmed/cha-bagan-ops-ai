package com.chabagan.ops.app.api;

import com.chabagan.ops.app.incident.IncidentLifecycle;
import com.chabagan.ops.app.remediation.git.RemediationReport;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** The pull requests of an incident's remediation (git adapter) and the evidence labels. Reads need no role. */
@RestController
public class RemediationQueryController {

    private final RemediationReport report;
    private final IncidentLifecycle lifecycle;

    public RemediationQueryController(RemediationReport report, IncidentLifecycle lifecycle) {
        this.report = report;
        this.lifecycle = lifecycle;
    }

    @GetMapping("/incidents/{id}/remediation")
    public Map<String, Object> remediation(@PathVariable String id) {
        lifecycle.state(id);                     // unknown incident: 404, never a neighbour
        return report.full(id);
    }
}
