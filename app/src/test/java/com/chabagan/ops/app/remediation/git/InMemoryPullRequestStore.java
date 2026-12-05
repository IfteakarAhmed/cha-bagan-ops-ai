package com.chabagan.ops.app.remediation.git;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The store of the unit tests: same contract as the Postgres one, no database. */
class InMemoryPullRequestStore implements PullRequestStore {

    final Map<String, PullRequest> byId = new LinkedHashMap<>();
    private int next = 1;

    @Override
    public Optional<PullRequest> findByKey(String datasetId, String key, String kind) {
        return byId.values().stream().filter(p -> p.datasetId.equals(datasetId) && p.idempotencyKey.equals(key) && p.kind.equals(kind)).findFirst();
    }

    @Override
    public Optional<PullRequest> findSynced(String datasetId, String actionId, String kind) {
        return byId.values().stream().filter(p -> p.datasetId.equals(datasetId) && actionId.equals(p.actionId) && p.kind.equals(kind)
                && PullRequest.SYNCED.equals(p.status)).reduce((a, b) -> b);
    }

    @Override
    public List<PullRequest> byIncident(String incidentId) {
        return new ArrayList<>(byId.values().stream().filter(p -> incidentId.equals(p.incidentId)).toList());
    }

    @Override
    public PullRequest create(PullRequest d) {
        Optional<PullRequest> existing = findByKey(d.datasetId, d.idempotencyKey, d.kind);
        if (existing.isPresent()) {
            return existing.get();
        }
        d.id = String.format("PR-%04d", next++);
        byId.put(d.id, d);
        return d;
    }

    @Override
    public void save(PullRequest pr) {
        byId.put(pr.id, pr);
    }
}
