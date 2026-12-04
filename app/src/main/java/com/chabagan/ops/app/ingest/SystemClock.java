package com.chabagan.ops.app.ingest;

import com.chabagan.ops.core.observe.Clock;
import java.time.Instant;

/** Wall-clock time, for live operation. */
public class SystemClock implements Clock {

    @Override
    public Instant now() {
        return Instant.now();
    }
}
