package com.chabagan.ops.app.remediation.git;

import com.chabagan.ops.core.observe.Clock;
import java.time.Instant;

/**
 * The GitOps controller (Argo CD / Flux in a real cluster), SIMULATED: it applies a merged commit by moving the deployed
 * pointer. The platform never writes the live configuration; it changes the repository, and this is the only thing that
 * "deploys" it. If the controller's desired state is not what the repository said just before the merge (somebody else
 * changed it), it does not overwrite anything: it reports a conflict.
 */
final class GitOpsController {

    /** APPLIED, CONFLICT (the deployed state is not the base the change was made on) or TIMEOUT (auto-sync paused / stalled). */
    record Sync(String outcome, String message, String deployedBefore, String deployedAfter) {
        static final String APPLIED = "applied";
        static final String CONFLICT = "conflict";
        static final String TIMEOUT = "timeout";
    }

    private final Clock clock;

    GitOpsController(Clock clock) {
        this.clock = clock;
    }

    /**
     * @param base the trunk commit the change was made on; the deployed state must have the same content
     * @param commit the merged commit to deploy
     */
    Sync sync(Sandbox sb, String dataset, String base, String commit, String prId, GitOpsConfig.Sync cfg) {
        Sandbox.Pointer now = sb.pointer(dataset);
        if (!sb.sameTree(dataset, now.commit(), base)) {
            return new Sync(Sync.CONFLICT, "the controller's desired state (" + shortHash(now.commit()) + ") differs from the base of this change ("
                    + shortHash(base) + "): someone changed it outside this pull request. Nothing was overwritten.", now.commit(), now.commit());
        }
        long deadline = System.nanoTime() + cfg.timeoutSeconds() * 1_000_000_000L;
        while (java.nio.file.Files.exists(sb.pausedFile(dataset))) {
            if (System.nanoTime() > deadline) {
                return new Sync(Sync.TIMEOUT, "the controller did not apply " + shortHash(commit) + " within " + cfg.timeoutSeconds()
                        + " s (auto-sync is paused: " + sb.pausedFile(dataset).getFileName() + " exists)", now.commit(), now.commit());
            }
            try {
                Thread.sleep(Math.max(10, cfg.pollMs()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Sync(Sync.TIMEOUT, "interrupted while waiting for the controller", now.commit(), now.commit());
            }
        }
        Instant at = clock.now();
        sb.writePointer(dataset, new Sandbox.Pointer(commit, now.commit(), at.toString(), "simulated GitOps controller", prId));
        return new Sync(Sync.APPLIED, "the simulated controller applied " + shortHash(commit), now.commit(), commit);
    }

    static String shortHash(String h) {
        return h == null ? "-" : h.length() > 7 ? h.substring(0, 7) : h;
    }
}
