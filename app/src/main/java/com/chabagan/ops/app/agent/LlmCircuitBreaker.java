package com.chabagan.ops.app.agent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Circuit breaker for the one outbound LLM adapter. CLOSED: calls go through. After {@code failureThreshold} consecutive
 * failures or timeouts it OPENs for {@code openSeconds}: calls are refused at once, without touching the network, and the
 * rules reasoner answers. After that one trial call is let through (HALF_OPEN): success closes the breaker, failure
 * re-opens it for another period. A reply the guardrails reject is NOT a failure here: the provider answered.
 *
 * <p>The period is real elapsed time on a monotonic clock, not the {@code Clock} port: in replay that port stands still at
 * the fixture's decision time, and a breaker that never reopens would never recover.
 */
@Component
public class LlmCircuitBreaker {

    public enum State {
        CLOSED, OPEN, HALF_OPEN
    }

    /** Thrown instead of a call while the breaker is open (or while the single half-open trial is out). */
    public static final class OpenException extends RuntimeException {
        public OpenException(String message) {
            super(message, null, false, false);
        }
    }

    private final LongSupplier nowMs;
    private State state = State.CLOSED;
    private int consecutiveFailures;
    private long openedAtMs;
    private long openMs;
    private String lastFailure;

    @Autowired
    public LlmCircuitBreaker() {
        this(() -> System.nanoTime() / 1_000_000);
    }

    LlmCircuitBreaker(LongSupplier nowMs) {
        this.nowMs = nowMs;
    }

    /** Called before a request. Returns normally if the call may go out, throws {@link OpenException} if not. */
    public synchronized void acquire(int openSeconds) {
        if (state == State.OPEN) {
            long left = openedAtMs + openMs - nowMs.getAsLong();
            if (left > 0) {
                throw new OpenException("circuit breaker open after " + consecutiveFailures + " consecutive failures (last: "
                        + lastFailure + "); next trial in " + (left + 999) / 1000 + " s");
            }
            state = State.HALF_OPEN;   // this caller is the single trial
            return;
        }
        if (state == State.HALF_OPEN) {
            throw new OpenException("circuit breaker half-open: the trial call is already in flight");
        }
    }

    public synchronized void success() {
        consecutiveFailures = 0;
        state = State.CLOSED;
        lastFailure = null;
    }

    public synchronized void failure(String reason, int failureThreshold, int openSeconds) {
        consecutiveFailures++;
        lastFailure = reason;
        if (state == State.HALF_OPEN || consecutiveFailures >= failureThreshold) {
            state = State.OPEN;
            openedAtMs = nowMs.getAsLong();
            openMs = openSeconds * 1000L;
        }
    }

    /** For {@code GET /agent/status}. An open breaker whose period has passed is reported as half_open (ready for a trial). */
    public synchronized Map<String, Object> snapshot() {
        State shown = state;
        long left = 0;
        if (state == State.OPEN) {
            left = openedAtMs + openMs - nowMs.getAsLong();
            if (left <= 0) {
                shown = State.HALF_OPEN;
                left = 0;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", shown.name().toLowerCase());
        m.put("consecutive_failures", consecutiveFailures);
        m.put("last_failure", lastFailure);
        m.put("retry_in_seconds", state == State.OPEN ? (left + 999) / 1000 : null);
        return m;
    }

    public synchronized boolean isOpen() {
        return state == State.OPEN && openedAtMs + openMs - nowMs.getAsLong() > 0;
    }

    public synchronized String lastFailure() {
        return lastFailure;
    }

    /** Tests: back to a closed, clean breaker. */
    public synchronized void reset() {
        state = State.CLOSED;
        consecutiveFailures = 0;
        lastFailure = null;
    }
}
