package com.chabagan.ops.app.ingest;

import com.chabagan.ops.core.observe.Clock;
import java.time.Instant;

/**
 * Replay clock: now = the decision time of the last replayed fixture, else its window end. Before anything has
 * been replayed there is no scenario time, and it falls back to the system time.
 */
public class FixtureClock implements Clock {

    private final ActiveScenario active;

    public FixtureClock(ActiveScenario active) {
        this.active = active;
    }

    @Override
    public Instant now() {
        return active.now().orElseGet(Instant::now);
    }
}
