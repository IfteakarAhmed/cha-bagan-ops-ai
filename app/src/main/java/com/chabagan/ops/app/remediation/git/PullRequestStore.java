package com.chabagan.ops.app.remediation.git;

import java.util.List;
import java.util.Optional;

/** Where pull request records are kept. The adapter saves after every step, so a crashed run can be resumed by its key. */
public interface PullRequestStore {

    Optional<PullRequest> findByKey(String datasetId, String idempotencyKey, String kind);

    /** The synced pull request of an applied action (what an undo reverts), if there is one. */
    Optional<PullRequest> findSynced(String datasetId, String actionId, String kind);

    List<PullRequest> byIncident(String incidentId);

    /** Allocates the id and inserts the record; if the key already has one, that one is returned instead (no second PR). */
    PullRequest create(PullRequest draft);

    void save(PullRequest pr);
}
