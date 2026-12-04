package com.chabagan.ops.app.worker;

import com.chabagan.ops.app.store.OutboxRepository;
import org.springframework.stereotype.Component;

/**
 * Fault switches for the chaos tests (P18): kill the worker at the worst moment and check nothing is lost or applied
 * twice. All off in production; nothing in the API sets them.
 */
@Component
public class WorkerFaults {

    /** Thrown to stop the worker dead, as a kill would. The executor never catches it, so no row is released or failed. */
    public static class WorkerCrash extends RuntimeException {
        public WorkerCrash(String message) {
            super(message, null, false, false);
        }
    }

    private volatile boolean crashAfterApply;

    /** The next job dies after the cluster was changed and before the audit record was written. One-shot. */
    public void crashAfterApplyOnce() {
        this.crashAfterApply = true;
    }

    void afterApply(OutboxRepository.Row row) {
        if (crashAfterApply) {
            crashAfterApply = false;
            throw new WorkerCrash("worker killed after applying outbox row " + row.id());
        }
    }
}
