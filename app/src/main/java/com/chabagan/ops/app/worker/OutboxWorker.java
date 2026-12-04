package com.chabagan.ops.app.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The worker loop: polls the outbox and hands rows to the {@link ActionExecutor}. Runs only when
 * {@code ops.worker.enabled=true}, which the {@code worker} Spring profile sets; the API process never executes.
 * Stopping the worker loses nothing: rows stay in the outbox and are taken when a worker is running again.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "ops.worker.enabled", havingValue = "true")
public class OutboxWorker {

    private final ActionExecutor executor;

    public OutboxWorker(ActionExecutor executor) {
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${ops.worker.poll-ms:500}")
    public void poll() {
        try {
            executor.drain();
        } catch (WorkerFaults.WorkerCrash crash) {
            throw crash;
        } catch (RuntimeException e) {
            // the store is down or a row is broken: the next poll tries again
        }
    }
}
